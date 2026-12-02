package com.pcmvp.agent.retrieval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.agent.chat.ChatAccessProvider;
import com.pcmvp.agent.chat.ChatHit;
import com.pcmvp.agent.chat.ChatProperties;
import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.llm.ModelTypes;
import com.pcmvp.llm.RerankClient;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.search.ChunkTokenizer;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * B 阶段混合召回：结构 / 词面 / 语义 → RRF → 特征 → rerank → EvidenceGate → sources。
 * <p>通道只产出候选和名次；特征与门禁在通道之外，所以加通道不用改门禁。
 * <p>降级链：语义失败 → 空候选；rerank 失败 → 用融合分；门禁 shadow → 只记录；全部失败 → no-hit（不是 500）。
 */
@Service
public class HybridRecallService {

    private static final Logger log = LoggerFactory.getLogger(HybridRecallService.class);

    private static final List<String> CITABLE_UNITS = List.of("clause", "table", "preamble", "paragraph");

    private final PolicyMapper policyMapper;
    private final JdbcTemplate jdbc;
    private final ChatProperties chatProps;
    private final SearchProperties props;
    private final ObjectProvider<ChatAccessProvider> accessProvider;
    private final ChunkTokenizer tokenizer;
    private final StructuredRecallChannel structured;
    private final LexicalRecallChannel lexical;
    private final SemanticRecallChannel semantic;
    private final RerankClient rerankClient;
    private final ModelConfigService models;
    private final EvidenceGate gate;

    public HybridRecallService(PolicyMapper policyMapper, JdbcTemplate jdbc,
                               ChatProperties chatProps, SearchProperties props,
                               ObjectProvider<ChatAccessProvider> accessProvider,
                               ChunkTokenizer tokenizer,
                               StructuredRecallChannel structured,
                               LexicalRecallChannel lexical,
                               SemanticRecallChannel semantic,
                               RerankClient rerankClient,
                               ModelConfigService models,
                               EvidenceGate gate) {
        this.policyMapper = policyMapper;
        this.jdbc = jdbc;
        this.chatProps = chatProps;
        this.props = props;
        this.accessProvider = accessProvider;
        this.tokenizer = tokenizer;
        this.structured = structured;
        this.lexical = lexical;
        this.semantic = semantic;
        this.rerankClient = rerankClient;
        this.models = models;
        this.gate = gate;
    }

    public boolean enabled() {
        return props.hybrid();
    }

    public record HybridResult(List<ChatHit> hits, int libraryCount, int policyCount,
                               int candidateCount, String retrievalMode, double topScore,
                               String gateReason, RetrievalTimings timings) {
        public HybridResult(List<ChatHit> hits, int libraryCount, int policyCount,
                            int candidateCount, String retrievalMode, double topScore,
                            String gateReason) {
            this(hits, libraryCount, policyCount, candidateCount, retrievalMode, topScore,
                    gateReason, RetrievalTimings.empty());
        }

        public boolean noHit() {
            return hits.isEmpty();
        }
    }

    public HybridResult recall(Long userId, String question) {
        RetrievalTimings.Builder timings = RetrievalTimings.builder();
        List<Long> libs = resolveLibraries(userId);
        int libraryCount = libs == null ? -1 : libs.size();
        if (libs != null && libs.isEmpty()) {
            timings.lapPolicyLoad();
            return new HybridResult(List.of(), libraryCount, 0, 0, "hybrid", 0.0,
                    "no-library", timings.build());
        }
        if (question == null || question.isBlank()) {
            timings.lapPolicyLoad();
            return new HybridResult(List.of(), libraryCount, 0, 0, "hybrid", 0.0,
                    "empty-question", timings.build());
        }

        List<Policy> policies = loadVisiblePolicies(libs);
        List<Long> policyIds = policies.stream().map(Policy::getId).toList();
        timings.lapPolicyLoad();
        if (policyIds.isEmpty()) {
            return new HybridResult(List.of(), libraryCount, 0, 0, "hybrid", 0.0,
                    "no-policy", timings.build());
        }
        List<String> terms = tokenizer.queryTerms(question);
        timings.lapTokenize();
        SearchQuery q = new SearchQuery(question, policyIds, terms);

        List<Candidate> structuredRows = safe(() -> structured.recall(q, props.getStructuredTopK()), "structured");
        timings.lapStructured();
        List<Candidate> lexicalRows = safe(() -> lexical.recall(q, props.getLexicalTopK()), "lexical");
        timings.lapLexical();
        List<Candidate> semanticRows = safe(() -> semantic.recall(q, props.getSemanticTopK()), "semantic");
        timings.lapSemantic();
        List<List<Candidate>> channelResults = List.of(structuredRows, lexicalRows, semanticRows);
        log.debug("hybrid channels structured={} lexical={} semantic={} terms={}",
                structuredRows.size(), lexicalRows.size(), semanticRows.size(), terms.size());
        List<RrfFusion.Fused> fused = RrfFusion.fuse(channelResults, props.getRrfK(), props.fusionRrf());
        timings.lapFusion();
        if (fused.isEmpty()) {
            return new HybridResult(List.of(), libraryCount, policyIds.size(), 0,
                    modeName(0, false, false), 0.0, "no-candidate", timings.build());
        }

        int top = Math.max(1, Math.min(props.getTopK(), fused.size()));
        List<RrfFusion.Fused> candidates = new ArrayList<>(fused.subList(0, top));
        Map<Long, ChunkRow> rows = loadChunks(candidates.stream().map(RrfFusion.Fused::chunkId).toList());
        candidates.removeIf(f -> !rows.containsKey(f.chunkId()));
        timings.lapChunkLoad();
        if (candidates.isEmpty()) {
            return new HybridResult(List.of(), libraryCount, policyIds.size(), fused.size(),
                    modeName(0, false, false), 0.0, "no-row", timings.build());
        }

        Map<Long, SearchFeatures> features = new HashMap<>();
        for (RrfFusion.Fused f : candidates) {
            features.put(f.chunkId(), FeatureCalculator.compute(question, terms, rows.get(f.chunkId())));
        }
        timings.lapFeatures();

        Map<Long, Double> rerankScores = rerank(question, candidates, rows);
        timings.lapRerank();
        List<Scored> scored = new ArrayList<>(candidates.size());
        for (RrfFusion.Fused f : candidates) {
            Double rs = rerankScores.get(f.chunkId());
            scored.add(new Scored(f, rows.get(f.chunkId()), features.get(f.chunkId()), rs));
        }
        scored.sort(scoreOrder(rerankScores));

        String gateReason = "off";
        if (!scored.isEmpty()) {
            Scored head = scored.get(0);
            EvidenceGate.Decision d = gate.decide(head.features, head.rerankScore);
            gateReason = d.reason();
            timings.lapGate();
            if (d.reject()) {
                return new HybridResult(List.of(), libraryCount, policyIds.size(), fused.size(),
                        modeName(rerankScores.size(), true, true), 0.0, d.reason(), timings.build());
            }
        } else {
            timings.lapGate();
        }

        return toHits(scored, policyIds.size(), libraryCount, fused.size(),
                !rerankScores.isEmpty(), gateReason, timings.build());
    }

    private HybridResult toHits(List<Scored> scored, int policyCount, int libraryCount,
                                int candidateCount, boolean reranked, String gateReason,
                                RetrievalTimings timings) {
        int limit = Math.max(1, chatProps.getMaxSources());
        Set<String> seen = new HashSet<>();
        List<ChatHit> out = new ArrayList<>();
        for (Scored s : scored) {
            ChunkRow r = s.row;
            if (r.content() == null || r.content().isBlank()) continue;
            String key = r.clauseId() != null ? "c:" + r.clauseId() : "k:" + r.id();
            if (!seen.add(key)) continue;
            double score = s.rerankScore != null ? s.rerankScore : s.fused.score();
            out.add(new ChatHit(r.policyId(), r.policyTitle(), r.clauseId(), r.clauseNo(),
                    r.id(), null, r.partNo(), r.unitType(), r.heading(), r.page(),
                    r.content(), score));
            if (out.size() >= limit) break;
        }
        double topScore = out.isEmpty() ? 0.0 : out.get(0).score();
        String mode = modeName(reranked ? 1 : 0, reranked, !"off".equals(gateReason)
                && gateReason != null);
        return new HybridResult(out, libraryCount, policyCount, candidateCount, mode, topScore,
                gateReason, timings);
    }

    private List<Candidate> safe(ChannelCall call, String name) {
        try {
            List<Candidate> rows = call.get();
            return rows == null ? List.of() : rows;
        } catch (RuntimeException e) {
            log.warn("{} channel failed, degrade to empty: {}", name, e.getMessage());
            return List.of();
        }
    }

    @FunctionalInterface
    private interface ChannelCall {
        List<Candidate> get();
    }

    private Map<Long, Double> rerank(String question, List<RrfFusion.Fused> candidates,
                                     Map<Long, ChunkRow> rows) {
        if (!props.isRerankEnabled() || candidates.isEmpty()) {
            return Map.of();
        }
        ModelProvider model = models.active(ModelTypes.RERANKER);
        if (model == null) {
            return Map.of();
        }
        String baseUrl = model.getBaseUrl() == null || model.getBaseUrl().isBlank()
                ? props.getRerankBaseUrl() : model.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            return Map.of();
        }
        int k = Math.max(1, Math.min(props.getRerankTopK(), candidates.size()));
        List<RrfFusion.Fused> top = candidates.subList(0, k);
        List<String> texts = new ArrayList<>(top.size());
        for (RrfFusion.Fused f : top) {
            ChunkRow r = rows.get(f.chunkId());
            String content = r.content() == null ? "" : r.content();
            if (content.length() > 1024) content = content.substring(0, 1024);
            texts.add((r.heading() == null ? "" : r.heading() + "\n") + content);
        }
        try {
            String apiKey = models.plainKey(model.getId());
            List<RerankClient.Score> scores = rerankClient.rerank(baseUrl, apiKey, question, texts);
            Map<Long, Double> out = new HashMap<>();
            for (RerankClient.Score s : scores) {
                if (s.index() >= 0 && s.index() < top.size()) {
                    out.put(top.get(s.index()).chunkId(), s.score());
                }
            }
            return out;
        } catch (RuntimeException e) {
            log.warn("rerank failed, fallback to fusion score: {}", e.getMessage());
            return Map.of();
        }
    }

    private Comparator<Scored> scoreOrder(Map<Long, Double> rerankScores) {
        return (a, b) -> {
            Double sa = rerankScores.get(a.fused.chunkId());
            Double sb = rerankScores.get(b.fused.chunkId());
            if (sa != null && sb != null) return Double.compare(sb, sa);
            if (sa != null) return -1;
            if (sb != null) return 1;
            int c = Double.compare(b.fused.score(), a.fused.score());
            return c != 0 ? c : Long.compare(a.row.id(), b.row.id());
        };
    }

    private Map<Long, ChunkRow> loadChunks(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        String in = SqlSupport.in(ids.size());
        String sql = """
                SELECT c.id, c.policy_id, p.title AS policy_title, p.doc_no,
                       c.clause_id, cl.clause_no, c.unit_type, c.part_no,
                       c.heading, c.page_no, c.content
                FROM policy_chunk c
                JOIN policy p ON p.id = c.policy_id
                LEFT JOIN clause cl ON cl.id = c.clause_id
                WHERE c.id IN (%s)
                """.formatted(in);
        List<ChunkRow> rows = jdbc.query(sql, (rs, i) -> new ChunkRow(
                rs.getLong("id"), rs.getLong("policy_id"), rs.getString("policy_title"),
                rs.getString("doc_no"),
                rs.getObject("clause_id") == null ? null : rs.getLong("clause_id"),
                rs.getString("clause_no"), rs.getString("unit_type"),
                rs.getInt("part_no"), rs.getString("heading"),
                rs.getObject("page_no") == null ? null : rs.getInt("page_no"),
                rs.getString("content")), ids.toArray());
        return rows.stream().collect(Collectors.toMap(ChunkRow::id, r -> r, (a, b) -> a, LinkedHashMap::new));
    }

    private List<Long> resolveLibraries(Long userId) {
        ChatAccessProvider provider = accessProvider.getIfAvailable();
        if (provider == null) return null;
        return provider.allowedLibraryIds(userId);
    }

    private List<Policy> loadVisiblePolicies(List<Long> libs) {
        LambdaQueryWrapper<Policy> w = new LambdaQueryWrapper<Policy>()
                .in(libs != null, Policy::getLibraryId, libs)
                .and(x -> x.isNull(Policy::getExpireDate)
                        .or().ge(Policy::getExpireDate, LocalDate.now()));
        List<Policy> rows = policyMapper.selectList(w);
        if (rows == null) return List.of();
        return rows.stream()
                .filter(p -> p != null && p.getId() != null)
                .filter(p -> libs == null || libs.contains(p.getLibraryId()))
                .filter(Objects::nonNull)
                .filter(p -> p.getExpireDate() == null || !p.getExpireDate().isBefore(LocalDate.now()))
                .filter(p -> !"archived".equalsIgnoreCase(p.getStatus()))
                .toList();
    }

    private String modeName(int reranked, boolean usedRerank, boolean gated) {
        StringBuilder sb = new StringBuilder("hybrid");
        if (props.fusionRrf()) sb.append(":rrf");
        if (usedRerank && reranked > 0) sb.append(":rerank");
        if (gated) sb.append(":gate");
        return sb.toString();
    }

    private static final class Scored {
        final RrfFusion.Fused fused;
        final ChunkRow row;
        final SearchFeatures features;
        final Double rerankScore;

        Scored(RrfFusion.Fused fused, ChunkRow row, SearchFeatures features, Double rerankScore) {
            this.fused = fused;
            this.row = row;
            this.features = features;
            this.rerankScore = rerankScore;
        }
    }
}
