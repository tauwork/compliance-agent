package com.pcmvp.agent.retrieval;

import com.pcmvp.llm.EmbeddingClient;
import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.llm.ModelTypes;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
    private final TransactionTemplate tx;
    private final AtomicLong lastWarnAt = new AtomicLong(0);

    public SemanticRecallChannel(JdbcTemplate jdbc, ModelConfigService models,
                                 EmbeddingClient client, SearchProperties props,
                                 PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.models = models;
        this.client = client;
        this.props = props;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public String name() {
        return "semantic";
    }

    @Override
    public List<Candidate> recall(SearchQuery q, int limit) {
        return recall(q, limit, SearchParams.of(props));
    }

    /**
     * 带参数版本：语义通道是"档位差异"最集中的地方（开关 + 召回宽度 + HNSW 会话参数）。
     *
     * <p><b>仍然读全局 {@code props} 的两处，是故意的</b>：{@code getEmbeddingBaseUrl()}（L66）
     * 与 {@code getQueryPrefix()}（L73）都在 {@code EvalTierService.FORBIDDEN} 里——
     * 前者可指向任意地址（SSRF），后者是模型的 instruction 对称性契约，
     * 一旦允许按档位改，两档之间比的不再是检索策略而是"谁改了模型输入格式"。
     * 与 {@code HybridRecallService} 保留 {@code getRerankBaseUrl()} 是同一道门。
     */
    public List<Candidate> recall(SearchQuery q, int limit, SearchParams params) {
        if (!params.semanticEnabled() || q.policyIds().isEmpty()) {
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
        // ⚠ 这两个式子的形态不要"理顺"。Math.min(limit, …) 在当前 hybrid 主路径上确实冗余
        //   （HybridRecallService 传的 limit 恒等于 semanticTopK），但 recall(q, limit, …) 是
        //   public 方法，其它调用方可以传更小的 limit：limit=5、semanticTopK=44 时
        //   kParts 现在是 5×7×2=70，去掉 min 就变成 44×7×2=616 —— 召回集合与延迟都会变。
        //   本轮目标是零漂移补全，不是顺手优化；要改单独立项、单独测。
        int kSem = Math.max(1, Math.min(limit, params.semanticTopK()));
        int kParts = Math.max(kSem, kSem * Math.max(1, params.partsPerChunkFactor()) * 2);
        String in = SqlSupport.in(q.policyIds().size());
        // 表达式必须与部分索引定义一致：embedding::vector(dim) + <=> + WHERE dim = N
        //
        // 启动不变式（003b）：policy_id / enabled / unit_type 过滤必须在 top_parts CTE 内，
        // 与 hnsw.iterative_scan 配合做 filtered ANN。放在 agg join 之后才滤时，CTE 只按
        // dim+model_id 取 kParts 条候选，扩库后可见策略占比下降会让召回静默变少。
        // 当前库只有 39 行、这个 bug 不触发；但数据量上来后症状是"召回悄悄掉、无报错"，
        // 所以必须保留内层 join + 内层 IN，不得因为"现在看不出差别"把它挪回外层。
        String sql = """
                WITH top_parts AS (
                  SELECT e.chunk_id,
                         (e.embedding::vector(%1$d) <=> CAST(? AS vector)) AS dist
                  FROM policy_chunk_embedding e
                  JOIN policy_chunk c ON c.id = e.chunk_id
                  WHERE e.dim = %1$d
                    AND e.model_id = ?
                    AND c.enabled
                    AND c.unit_type IN ('clause','table','preamble','paragraph')
                    AND c.policy_id IN (%2$s)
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
        int requestedEf = Math.max(1, params.hnswEfSearch());
        try {
            List<Candidate> out = tx.<List<Candidate>>execute(status -> {
                // SET / SET LOCAL 是连接级会话参数：HikariCP 复用连接会把 ef_search 串给别的查询。
                // autocommit 下 SET LOCAL 语句结束即失效、退回 pgvector 默认 40。
                // 因此用 set_config(..., true)（事务局部）+ 查询 + current_setting 回读，
                // 并把三者包在同一个事务里；失败一律 no-cache 返回空候选（fail-closed）。
                jdbc.queryForObject("SELECT set_config('hnsw.ef_search', ?, true)", String.class,
                        String.valueOf(requestedEf));
                // 取值归一化在 SearchParams.normalizedHnswIterativeScan() 里，这里只负责发 SQL。
                // 消费端不得自行 trim()/equalsIgnoreCase()/兜底——归一化一旦有第二份实现，
                // 就会出现"档位配 strict_order、运行时按别的跑、报告写第三个值"。
                // null 表示不 SET，沿用 Pg 会话默认（非法值也归到这一类）。
                String scan = params.normalizedHnswIterativeScan();
                if (scan != null) {
                    jdbc.queryForObject("SELECT set_config('hnsw.iterative_scan', ?, true)", String.class, scan);
                }
                List<Candidate> rows = jdbc.query(sql, ps -> {
                    int i = 1;
                    ps.setString(i++, vector);
                    ps.setLong(i++, model.getId());
                    for (Long id : q.policyIds()) ps.setLong(i++, id);
                    ps.setString(i++, vector);
                    ps.setInt(i++, kParts);
                    for (Long id : q.policyIds()) ps.setLong(i++, id);
                    ps.setInt(i, kSem);
                }, (rs, i) -> new Candidate(rs.getLong("id"), name(), i + 1, 1.0 - rs.getDouble("dist")));
                // 回读必须是事务内"另起一条语句"：确认局部设置真的生效、不是 autocommit 下退回默认 40。
                // 回读不等于 requested 就丢弃整批候选——宁可少召回，也不把串味的连接结果当真。
                String actual = jdbc.queryForObject("SELECT current_setting('hnsw.ef_search')", String.class);
                if (!String.valueOf(requestedEf).equals(actual)) {
                    log.warn("hnsw.ef_search readback mismatch requested={} actual={} modelId={} — discard candidates",
                            requestedEf, actual, model.getId());
                    return List.of();
                }
                return rows;
            });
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
