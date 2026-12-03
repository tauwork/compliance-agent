package com.pcmvp.agent.chat;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.pcmvp.agent.retrieval.HybridRecallService;
import com.pcmvp.agent.retrieval.RetrievalTimings;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.domain.PolicyQa;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.mapper.PolicyQaMapper;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * 政策库问答召回（P0-1 ~ P0-3）：先按有效期与知识库权限圈定政策，再读分片（旧政策回退条款），
 * 按可解释权重打分、按 clause 去重，最后按阈值拒答。
 * <p>关键词提取沿用旧实现（23 词 + 2-gram 兜底），本阶段只更换检索源与过滤条件。
 */
@Service
public class ChatRecallService {

    private static final Logger log = LoggerFactory.getLogger(ChatRecallService.class);

    private static final List<String> WHITELIST = List.of(
            "进场", "挂牌", "评估", "决议", "成交", "转让", "处置", "担保",
            "租赁", "豁免", "批准", "备案", "有效期", "账面价值", "非公开协议", "重新评估",
            "重新决策", "不进场", "免于进场", "交易机构", "产权交易");

    private static final List<String> QA_WHITELIST = List.of(
            "进场", "挂牌", "评估", "决议", "担保", "租赁", "有效期", "竞价", "租金", "反担保");

    /** 可参与检索的分片类型；chapter/section 不参与。 */
    private static final List<String> CITABLE_UNITS = List.of("clause", "table", "preamble", "paragraph");

    private static final int CANDIDATE_LIMIT = 200;
    private static final int QA_CANDIDATE_LIMIT = 50;

    private final PolicyMapper policyMapper;
    private final ClauseMapper clauseMapper;
    private final PolicyChunkMapper chunkMapper;
    private final PolicyQaMapper qaMapper;
    private final ChatProperties props;
    private final ObjectProvider<ChatAccessProvider> accessProvider;
    /** 检索形状参数（18 键）的来源。评测档位要能覆盖它，所以必须持有，不能再让 hybrid 内部自己去 of()。 */
    private final SearchProperties searchProps;

    /** B 阶段混合召回；单测手工构造时为 null，自动走 legacy。 */
    @Autowired(required = false)
    private HybridRecallService hybridRecall;

    private final AtomicBoolean accessWarned = new AtomicBoolean(false);

    /**
     * 唯一的构造器。<b>不存在"少传一个 SearchProperties"的便利构造器</b>，故意的：
     * 那种构造器内部只能 {@code new SearchProperties()}，而它的 {@code mode} 是
     * {@code legacy} —— 用它装配出来的服务会把 E2–E6 全部静默退化成 E1，
     * 没有报错、没有日志、没有告警。这类"默认值恰好指向最坏分支"的便利构造器，
     * 省下的是一行参数，赔上的是整批实验数据。
     */
    @Autowired
    public ChatRecallService(PolicyMapper policyMapper, ClauseMapper clauseMapper,
                             PolicyChunkMapper chunkMapper, PolicyQaMapper qaMapper,
                             ChatProperties props, ObjectProvider<ChatAccessProvider> accessProvider,
                             SearchProperties searchProps) {
        this.policyMapper = policyMapper;
        this.clauseMapper = clauseMapper;
        this.chunkMapper = chunkMapper;
        this.qaMapper = qaMapper;
        this.props = props;
        this.accessProvider = accessProvider;
        this.searchProps = searchProps;
    }

    public RecallResult recall(Long userId, String question) {
        return recall(userId, question, SearchParams.of(searchProps));
    }

    /**
     * 带检索参数的入口（评测执行器用）。
     * <p>默认入口保留不加参数，是为了让"没配覆盖"的路径<b>零漂移</b>：
     * 它的行为和改造前逐位相同（读全局单例）。评测路径才传 {@code params}。
     */
    public RecallResult recall(Long userId, String question, SearchParams params) {
        long started = System.nanoTime();
        RecallResult result = recallInternal(userId, question, params);
        double totalMs = (System.nanoTime() - started) / 1_000_000.0;
        return result.withTimings(result.timings().withTotalMs(totalMs));
    }

    private RecallResult recallInternal(Long userId, String question, SearchParams params) {
        // B 阶段开关：hybrid 走通道 + RRF + rerank + gate；legacy 保留 A 阶段行为
        // ⚠ 这里的 enabled() 必须带 params：不带的话它内部 of(props) 一次，
        //   E1（mode=legacy）也会被判成 hybrid，选 E1 实际跑别人的档位。
        if (hybridRecall != null && hybridRecall.enabled(params)) {
            try {
                HybridRecallService.HybridResult r = hybridRecall.recall(userId, question, params);
                return new RecallResult(r.hits(), r.libraryCount(), r.policyCount(),
                        r.candidateCount(), r.retrievalMode(), r.topScore(), r.gateReason(), r.timings());
            } catch (RuntimeException e) {
                // 通道内部已降级；这里兜住混合链路的意外异常，回退 legacy 而不是 500
                log.warn("hybrid recall failed, fallback to legacy: {}", e.getMessage());
            }
        }
        // legacy 分支刻意不读 params：E1 要验证的就是「A 阶段老链路」，
        // 它的输入是 ChatProperties（会话级）+ 条款/分片 LIKE 召回，18 个检索形状参数
        // 在这条链上没有对应物。让 legacy 也"尊重"这些参数，等于把 legacy 重写成 hybrid，
        // E1 也就不再是对照组了。
        List<Long> libs = resolveLibraries(userId);
        int libraryCount = libs == null ? -1 : libs.size();
        if (libs != null && libs.isEmpty()) {
            return RecallResult.noHit(libraryCount, 0, "none");
        }
        if (question == null || question.isBlank()) {
            return RecallResult.noHit(libraryCount, 0, "none");
        }

        List<Term> terms = terms(question);
        if (terms.isEmpty()) {
            return RecallResult.noHit(libraryCount, 0, "none");
        }

        List<Policy> policies = loadVisiblePolicies(libs);
        if (policies.isEmpty()) {
            return RecallResult.noHit(libraryCount, 0, "none");
        }
        Map<Long, Policy> policyById = policies.stream()
                .collect(Collectors.toMap(Policy::getId, p -> p, (a, b) -> a, LinkedHashMap::new));
        Set<Long> policyIds = policyById.keySet();

        String configured = normalizeRetrieval(props.getRetrieval());
        Set<Long> chunkPolicies;
        if ("clause".equals(configured)) {
            chunkPolicies = Set.of();
        } else if ("chunk".equals(configured)) {
            // 强制 chunk：不回退 clause，便于验证分片数据本身
            chunkPolicies = new HashSet<>(policyIds);
        } else {
            chunkPolicies = policiesWithChunks(policyIds);
        }
        Set<Long> clausePolicies = new HashSet<>(policyIds);
        clausePolicies.removeAll(chunkPolicies);

        List<ChatHit> candidates = new ArrayList<>();
        int rawCandidates = 0;

        if (!chunkPolicies.isEmpty()) {
            List<PolicyChunk> chunks = searchChunks(chunkPolicies, terms);
            rawCandidates += chunks.size();
            candidates.addAll(toChunkHits(chunks, policyById, terms));
        }
        if (!clausePolicies.isEmpty()) {
            List<Clause> clauses = searchClauses(clausePolicies, terms);
            rawCandidates += clauses.size();
            candidates.addAll(toClauseHits(clauses, policyById, terms));
        }

        List<ChatHit> qaHits = recallQa(policyIds, policyById, question);
        rawCandidates += qaHits.size();
        candidates.addAll(qaHits);

        List<ChatHit> ranked = rank(candidates);
        double topScore = ranked.isEmpty() ? 0.0 : ranked.get(0).score();
        String retrievalMode = retrievalMode(configured, chunkPolicies, clausePolicies);

        if (ranked.isEmpty() || topScore < props.getMinScore()) {
            return RecallResult.rejected(libraryCount, policyIds.size(), rawCandidates,
                    retrievalMode, topScore);
        }

        int limit = Math.max(1, props.getMaxSources());
        List<ChatHit> limited = ranked.size() <= limit
                ? List.copyOf(ranked) : List.copyOf(ranked.subList(0, limit));
        return new RecallResult(limited, libraryCount, policyIds.size(), rawCandidates,
                retrievalMode, topScore);
    }

    /** 未配置 provider 时不过滤并只告警一次，避免测试/本地环境启动失败。 */
    private List<Long> resolveLibraries(Long userId) {
        ChatAccessProvider provider = accessProvider.getIfAvailable();
        if (provider == null) {
            if (accessWarned.compareAndSet(false, true)) {
                log.warn("ChatAccessProvider missing: chat recall skips library filtering");
            }
            return null;
        }
        return provider.allowedLibraryIds(userId);
    }

    private List<Policy> loadVisiblePolicies(List<Long> libs) {
        LambdaQueryWrapper<Policy> w = new LambdaQueryWrapper<Policy>()
                .in(libs != null, Policy::getLibraryId, libs)
                .and(x -> x.isNull(Policy::getExpireDate)
                        .or().ge(Policy::getExpireDate, LocalDate.now()));
        List<Policy> rows = policyMapper.selectList(w);
        if (rows == null) {
            return List.of();
        }
        // wrapper 已过滤；这里再做一次，兼容 mapper 被 mock 或旧数据异常的情况
        return rows.stream()
                .filter(p -> p != null && p.getId() != null)
                .filter(p -> libs == null || libs.contains(p.getLibraryId()))
                .filter(ChatRecallService::visible)
                .toList();
    }

    private static boolean visible(Policy p) {
        if (p.getExpireDate() != null && p.getExpireDate().isBefore(LocalDate.now())) {
            return false;
        }
        return !"archived".equalsIgnoreCase(p.getStatus());
    }

    private Set<Long> policiesWithChunks(Set<Long> policyIds) {
        if (policyIds.isEmpty()) {
            return Set.of();
        }
        List<Object> rows = chunkMapper.selectObjs(new LambdaQueryWrapper<PolicyChunk>()
                .select(PolicyChunk::getPolicyId)
                .in(PolicyChunk::getPolicyId, policyIds)
                .eq(PolicyChunk::getEnabled, true)
                .in(PolicyChunk::getUnitType, CITABLE_UNITS));
        if (rows == null) {
            return Set.of();
        }
        return rows.stream()
                .filter(Objects::nonNull)
                .map(o -> o instanceof Number n ? n.longValue() : Long.parseLong(o.toString()))
                .collect(Collectors.toSet());
    }

    private List<PolicyChunk> searchChunks(Set<Long> policyIds, List<Term> terms) {
        LambdaQueryWrapper<PolicyChunk> w = new LambdaQueryWrapper<PolicyChunk>()
                .in(PolicyChunk::getPolicyId, policyIds)
                .eq(PolicyChunk::getEnabled, true)
                .in(PolicyChunk::getUnitType, CITABLE_UNITS)
                .and(x -> applyOrLike(x, terms, PolicyChunk::getContent, PolicyChunk::getHeading))
                .orderByAsc(PolicyChunk::getId)
                .last("LIMIT " + CANDIDATE_LIMIT);
        List<PolicyChunk> rows = chunkMapper.selectList(w);
        return rows == null ? List.of() : rows;
    }

    private List<Clause> searchClauses(Set<Long> policyIds, List<Term> terms) {
        LambdaQueryWrapper<Clause> w = new LambdaQueryWrapper<Clause>()
                .in(Clause::getPolicyId, policyIds)
                .eq(Clause::getStatus, "active")
                .and(x -> applyOrLike(x, terms, Clause::getContent, Clause::getTitle))
                .orderByAsc(Clause::getId)
                .last("LIMIT " + CANDIDATE_LIMIT);
        List<Clause> rows = clauseMapper.selectList(w);
        return rows == null ? List.of() : rows;
    }

    private List<ChatHit> toChunkHits(List<PolicyChunk> chunks, Map<Long, Policy> policyById,
                                      List<Term> terms) {
        Set<Long> clauseIds = chunks.stream()
                .map(PolicyChunk::getClauseId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Clause> clauseById = loadClauses(clauseIds);

        List<ChatHit> hits = new ArrayList<>();
        for (PolicyChunk k : chunks) {
            if (k == null || k.getContent() == null || k.getContent().isBlank()) {
                continue;
            }
            if (!Boolean.TRUE.equals(k.getEnabled()) || !CITABLE_UNITS.contains(k.getUnitType())) {
                continue;
            }
            Policy p = policyById.get(k.getPolicyId());
            if (p == null) {
                continue;
            }
            Clause c = null;
            if (k.getClauseId() != null) {
                c = clauseById.get(k.getClauseId());
                // 父条款已失效/缺失时不再引用，避免分片与条款状态打架
                if (c == null || "obsolete".equals(c.getStatus())) {
                    continue;
                }
            }
            String clauseNo = c == null ? null : c.getClauseNo();
            Integer page = k.getPageNo() != null ? k.getPageNo() : (c == null ? null : c.getPageNo());
            double score = score(k.getContent(), k.getHeading(), clauseNo, k.getUnitType(), terms);
            if (score <= 0) {
                continue;
            }
            hits.add(new ChatHit(p.getId(), p.getTitle(), k.getClauseId(), clauseNo,
                    k.getId(), null, partNo(k), k.getUnitType(), k.getHeading(), page,
                    k.getContent(), score));
        }
        return hits;
    }

    private List<ChatHit> toClauseHits(List<Clause> clauses, Map<Long, Policy> policyById,
                                       List<Term> terms) {
        List<ChatHit> hits = new ArrayList<>();
        for (Clause c : clauses) {
            if (c == null || c.getContent() == null || c.getContent().isBlank()) {
                continue;
            }
            if (!"active".equals(c.getStatus())) {
                continue;
            }
            Policy p = policyById.get(c.getPolicyId());
            if (p == null) {
                continue;
            }
            double score = score(c.getContent(), c.getTitle(), c.getClauseNo(), "clause", terms);
            if (score <= 0) {
                continue;
            }
            hits.add(new ChatHit(p.getId(), p.getTitle(), c.getId(), c.getClauseNo(),
                    null, null, 1, "clause", c.getTitle(), c.getPageNo(), c.getContent(), score));
        }
        return hits;
    }

    private List<ChatHit> recallQa(Set<Long> policyIds, Map<Long, Policy> policyById, String question) {
        List<Term> terms = qaTerms(question);
        if (terms.isEmpty() || policyIds.isEmpty()) {
            return List.of();
        }
        LambdaQueryWrapper<PolicyQa> w = new LambdaQueryWrapper<PolicyQa>()
                .in(PolicyQa::getPolicyId, policyIds)
                .and(x -> applyOrLike(x, terms, PolicyQa::getQuestion, PolicyQa::getAnswer))
                .orderByAsc(PolicyQa::getId)
                .last("LIMIT " + QA_CANDIDATE_LIMIT);
        List<PolicyQa> rows = qaMapper.selectList(w);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }

        Set<Long> chunkIds = rows.stream()
                .map(PolicyQa::getChunkId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, PolicyChunk> chunkById = loadChunks(chunkIds);
        Set<Long> clauseIds = chunkById.values().stream()
                .map(PolicyChunk::getClauseId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Clause> clauseById = loadClauses(clauseIds);

        List<ChatHit> hits = new ArrayList<>();
        for (PolicyQa qa : rows) {
            if (qa == null || qa.getAnswer() == null || qa.getAnswer().isBlank()) {
                continue;
            }
            Policy p = policyById.get(qa.getPolicyId());
            if (p == null) {
                continue;
            }
            Long clauseId = null;
            String clauseNo = null;
            Integer page = null;
            Integer partNo = 1;
            if (qa.getChunkId() != null) {
                PolicyChunk k = chunkById.get(qa.getChunkId());
                // 分片已禁用/缺失时问答不再作为依据，保证“禁用分片影响问答”
                if (k == null || !Boolean.TRUE.equals(k.getEnabled())
                        || !CITABLE_UNITS.contains(k.getUnitType())) {
                    continue;
                }
                clauseId = k.getClauseId();
                if (clauseId != null) {
                    Clause c = clauseById.get(clauseId);
                    if (c == null || "obsolete".equals(c.getStatus())) {
                        continue;
                    }
                    clauseNo = c.getClauseNo();
                    page = k.getPageNo() != null ? k.getPageNo() : c.getPageNo();
                } else {
                    page = k.getPageNo();
                }
                partNo = partNo(k);
            }
            double score = score(qa.getQuestion() + "\n" + qa.getAnswer(),
                    qa.getQuestion(), clauseNo, "qa", terms);
            if (score <= 0) {
                continue;
            }
            hits.add(new ChatHit(p.getId(), p.getTitle(), clauseId, clauseNo, qa.getChunkId(),
                    qa.getId(), partNo, "qa", qa.getQuestion(), page, qa.getAnswer(), score));
        }
        return hits;
    }

    private Map<Long, Clause> loadClauses(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<Clause> rows = clauseMapper.selectBatchIds(ids);
        if (rows == null) {
            return Map.of();
        }
        Map<Long, Clause> map = new HashMap<>();
        for (Clause c : rows) {
            if (c != null && c.getId() != null) {
                map.put(c.getId(), c);
            }
        }
        return map;
    }

    private Map<Long, PolicyChunk> loadChunks(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<PolicyChunk> rows = chunkMapper.selectBatchIds(ids);
        if (rows == null) {
            return Map.of();
        }
        Map<Long, PolicyChunk> map = new HashMap<>();
        for (PolicyChunk k : rows) {
            if (k != null && k.getId() != null) {
                map.put(k.getId(), k);
            }
        }
        return map;
    }

    /** 分数降序；同一 clause 只留最高分片，无父条款按 chunkId / qaId 去重。 */
    private static List<ChatHit> rank(List<ChatHit> candidates) {
        List<ChatHit> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparingDouble(ChatHit::score).reversed());
        Set<String> seen = new HashSet<>();
        List<ChatHit> out = new ArrayList<>();
        for (ChatHit h : sorted) {
            if (h.content() == null || h.content().isBlank()) {
                continue;
            }
            if (seen.add(dedupeKey(h))) {
                out.add(h);
            }
        }
        return out;
    }

    private static String dedupeKey(ChatHit h) {
        if (h.clauseId() != null) {
            return "c:" + h.clauseId();
        }
        if (h.chunkId() != null) {
            return "k:" + h.chunkId();
        }
        if (h.qaId() != null) {
            return "q:" + h.qaId();
        }
        return "x:" + h.policyId() + ":" + h.unitType() + ":" + h.heading();
    }

    static double score(String content, String heading, String clauseNo, String unitType,
                        List<Term> terms) {
        if (content == null || content.isBlank() || terms == null || terms.isEmpty()) {
            return 0;
        }
        double wordScore = 0;
        boolean titleHit = false;
        for (Term t : terms) {
            if (content.contains(t.text())) {
                wordScore += t.weight();
            }
            if ((heading != null && heading.contains(t.text()))
                    || (clauseNo != null && clauseNo.contains(t.text()))) {
                titleHit = true;
            }
        }
        double base = wordScore + (titleHit ? 2.0 : 0.0);
        return base * factor(unitType);
    }

    private static double factor(String unitType) {
        if ("table".equals(unitType)) {
            return 0.9;
        }
        if ("preamble".equals(unitType) || "paragraph".equals(unitType)) {
            return 0.6;
        }
        return 1.0;
    }

    private static int partNo(PolicyChunk k) {
        return k.getPartNo() == null ? 1 : k.getPartNo();
    }

    private static String normalizeRetrieval(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return "clause".equals(v) || "chunk".equals(v) ? v : "auto";
    }

    private String retrievalMode(String configured,
                                 Set<Long> chunkPolicies, Set<Long> clausePolicies) {
        if ("clause".equals(configured)) {
            return "clause";
        }
        if ("chunk".equals(configured)) {
            return "chunk";
        }
        if (!chunkPolicies.isEmpty() && !clausePolicies.isEmpty()) {
            return "mixed";
        }
        return chunkPolicies.isEmpty() ? "clause" : "chunk";
    }

    private static <T> void applyOrLike(LambdaQueryWrapper<T> w, List<Term> terms,
                                        SFunction<T, ?> contentCol, SFunction<T, ?> titleCol) {
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) {
                w.or();
            }
            w.like(contentCol, terms.get(i).text());
            if (titleCol != null) {
                w.or().like(titleCol, terms.get(i).text());
            }
        }
    }

    /** 旧链路关键词：命中白名单取 23 词，否则取问题前两个 2-gram。 */
    static List<Term> terms(String q) {
        Map<String, Term> found = new LinkedHashMap<>();
        for (String w : WHITELIST) {
            if (q != null && q.contains(w)) {
                found.putIfAbsent(w, new Term(w, 3.0));
            }
        }
        if (found.isEmpty() && q != null) {
            int n = 0;
            for (int i = 0; i + 2 <= q.length() && n < 2; i++, n++) {
                String g = q.substring(i, i + 2);
                found.putIfAbsent(g, new Term(g, 1.0));
            }
        }
        return List.copyOf(found.values());
    }

    /** QA 关键词保持旧实现：10 词白名单，否则取问题前 4 个字。 */
    static List<Term> qaTerms(String q) {
        Map<String, Term> found = new LinkedHashMap<>();
        for (String w : QA_WHITELIST) {
            if (q != null && q.contains(w)) {
                found.putIfAbsent(w, new Term(w, 3.0));
            }
        }
        if (found.isEmpty() && q != null && q.length() >= 2) {
            String g = q.substring(0, Math.min(4, q.length()));
            found.put(g, new Term(g, 1.0));
        }
        return List.copyOf(found.values());
    }

    record Term(String text, double weight) {
    }

    /** 召回结果：hits 已按阈值过滤、去重并截断到 maxSources。 */
    public record RecallResult(List<ChatHit> hits, int libraryCount, int policyCount,
                               int candidateCount, String retrievalMode, double topScore,
                               String gateReason, RetrievalTimings timings) {

        /** 兼容既有构造点：没有门禁信息与分段耗时。 */
        public RecallResult(List<ChatHit> hits, int libraryCount, int policyCount,
                            int candidateCount, String retrievalMode, double topScore) {
            this(hits, libraryCount, policyCount, candidateCount, retrievalMode, topScore,
                    null, RetrievalTimings.empty());
        }

        public RecallResult withTimings(RetrievalTimings value) {
            return new RecallResult(hits, libraryCount, policyCount, candidateCount,
                    retrievalMode, topScore, gateReason, value);
        }

        static RecallResult noHit(int libraryCount, int policyCount, String retrievalMode) {
            return new RecallResult(List.of(), libraryCount, policyCount, 0, retrievalMode, 0.0);
        }

        static RecallResult rejected(int libraryCount, int policyCount, int candidateCount,
                                     String retrievalMode, double topScore) {
            return new RecallResult(List.of(), libraryCount, policyCount, candidateCount,
                    retrievalMode, topScore);
        }

        public boolean noHit() {
            return hits.isEmpty();
        }
    }
}
