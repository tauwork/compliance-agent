package com.pcmvp.agent.retrieval;

import com.pcmvp.llm.EmbeddingClient;
import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.llm.ModelTypes;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 语义通道：query 加指令前缀 → TEI /embed → HNSW（§2.4）。
 * <p>任何失败（TEI 停 / 超时 / 扩展缺失 / 模型缺失）都返回空候选 + warn，不抛异常。
 * <p>语义通道救不了拒答：余弦永远返回“最像的那一条”，拒答判定不依赖向量分。
 */
@Component
public class SemanticRecallChannel implements RecallChannel {

    private static final Logger log = LoggerFactory.getLogger(SemanticRecallChannel.class);

    private final JdbcTemplate jdbc;
    private final ModelConfigService models;
    private final EmbeddingClient client;
    private final SearchProperties props;
    private final AtomicLong lastWarnAt = new AtomicLong(0);

    public SemanticRecallChannel(JdbcTemplate jdbc, ModelConfigService models,
                                 EmbeddingClient client, SearchProperties props) {
        this.jdbc = jdbc;
        this.models = models;
        this.client = client;
        this.props = props;
    }

    @Override
    public String name() {
        return "semantic";
    }

    @Override
    public List<Candidate> recall(SearchQuery q, int limit) {
        if (!props.isSemanticEnabled() || q.policyIds().isEmpty()) {
            return List.of();
        }
        ModelProvider model = models.active(ModelTypes.EMBEDDING);
        if (model == null) {
            warnOnce("semantic channel skipped: no active EMBEDDING model");
            return List.of();
        }
        String baseUrl = model.getBaseUrl() == null || model.getBaseUrl().isBlank()
                ? props.getEmbeddingBaseUrl() : model.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            warnOnce("semantic channel skipped: EMBEDDING base URL empty");
            return List.of();
        }
        float[] vec;
        try {
            String prefix = props.getQueryPrefix() == null ? "" : props.getQueryPrefix();
            String apiKey = models.plainKey(model.getId());
            vec = client.embed(baseUrl, apiKey, prefix + (q.question() == null ? "" : q.question()));
        } catch (Exception e) {
            warnOnce("semantic channel failed: " + e.getMessage());
            return List.of();
        }
        int dim = vec.length;
        if (dim <= 0) {
            warnOnce("semantic channel failed: empty embedding");
            return List.of();
        }
        String vector = EmbeddingClient.toPgVector(vec);
        // 过滤场景下 HNSW 先走图后过滤，候选可能不足；0.8+ 用 iterative_scan 补偿。
        try {
            jdbc.execute("SET hnsw.ef_search = " + Math.max(1, props.getHnswEfSearch()));
            String scan = props.getHnswIterativeScan();
            if ("relaxed_order".equals(scan) || "strict_order".equals(scan) || "off".equals(scan)) {
                jdbc.execute("SET hnsw.iterative_scan = " + scan);
            }
        } catch (RuntimeException e) {
            log.debug("set hnsw session params failed: {}", e.getMessage());
        }
        int kSem = Math.max(1, Math.min(limit, props.getSemanticTopK()));
        int kParts = Math.max(kSem, kSem * Math.max(1, props.getPartsPerChunkFactor()) * 2);
        String in = SqlSupport.in(q.policyIds().size());
        // 表达式必须与部分索引定义一致：embedding::vector(dim) + <=> + WHERE dim = N
        String sql = """
                WITH top_parts AS (
                  SELECT e.chunk_id,
                         (e.embedding::vector(%1$d) <=> CAST(? AS vector)) AS dist
                  FROM policy_chunk_embedding e
                  WHERE e.dim = %1$d
                    AND e.model_id = ?
                  ORDER BY (e.embedding::vector(%1$d) <=> CAST(? AS vector))
                  LIMIT ?
                ),
                agg AS (
                  SELECT chunk_id, min(dist) AS dist
                  FROM top_parts GROUP BY chunk_id
                )
                SELECT c.id, a.dist
                FROM agg a
                JOIN policy_chunk c ON c.id = a.chunk_id
                WHERE c.enabled
                  AND c.unit_type IN ('clause','table','preamble','paragraph')
                  AND c.policy_id IN (%2$s)
                ORDER BY a.dist, c.id
                LIMIT ?
                """.formatted(dim, in);
        try {
            List<Candidate> out = jdbc.query(sql, ps -> {
                int i = 1;
                ps.setString(i++, vector);
                ps.setLong(i++, model.getId());
                ps.setString(i++, vector);
                ps.setInt(i++, kParts);
                for (Long id : q.policyIds()) ps.setLong(i++, id);
                ps.setInt(i, kSem);
            }, (rs, i) -> new Candidate(rs.getLong("id"), name(), i + 1, 1.0 - rs.getDouble("dist")));
            log.debug("semantic channel modelId={} dim={} candidates={}", model.getId(), dim, out.size());
            return out;
        } catch (RuntimeException e) {
            warnOnce("semantic channel query failed: " + e.getMessage());
            return List.of();
        }
    }

    private void warnOnce(String msg) {
        long now = System.currentTimeMillis();
        long last = lastWarnAt.get();
        if (now - last < 60_000 || !lastWarnAt.compareAndSet(last, now)) {
            return;
        }
        log.warn(msg);
    }
}
