package com.pcmvp.policy.search;

import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.llm.ModelTypes;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 切换默认向量模型的守门人：
 * 1. 维度必须已探测；2. 该维度必须有 HNSW 部分索引；3. 通过后按新 model_id 批量入队。
 * <p>旧模型向量不删，保留 A/B 对比。
 */
@Service
public class SearchModelService {

    private final ModelConfigService models;
    private final EmbeddingJobService jobs;
    private final SearchProperties props;
    private final JdbcTemplate jdbc;

    public SearchModelService(ModelConfigService models, EmbeddingJobService jobs,
                              SearchProperties props, JdbcTemplate jdbc) {
        this.models = models;
        this.jobs = jobs;
        this.props = props;
        this.jdbc = jdbc;
    }

    /** 设为默认之前调用：不满足条件直接 400/409，避免默认已改但索引不可用。 */
    public void beforeSetDefault(Long id) {
        ModelProvider p = models.get(id);
        if (p == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "配置不存在");
        }
        if (!ModelTypes.EMBEDDING.equals(ModelTypes.normalize(p.getModelType()))) {
            return;
        }
        int dim = p.getDim() == null ? 0 : p.getDim();
        if (dim <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "请先点“测试连接”自动探测维度，手填维度会建错索引");
        }
        if (!hasHnswIndex(dim)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该维度未建 HNSW 索引（dim=" + dim + "），需先执行迁移或新增部分索引");
        }
    }

    /** 设为默认之后调用：按新模型批量入队，返回任务数。 */
    public int afterSetDefault(Long id) {
        ModelProvider p = models.get(id);
        if (p == null || !ModelTypes.EMBEDDING.equals(ModelTypes.normalize(p.getModelType()))) {
            return 0;
        }
        return jobs.enqueueAll();
    }

    public boolean hasHnswIndex(int dim) {
        Long n = jdbc.queryForObject("""
                SELECT count(*) FROM pg_indexes
                WHERE schemaname = current_schema()
                  AND tablename = 'policy_chunk_embedding'
                  AND indexname = ?
                """, Long.class, "idx_pce_hnsw_" + dim);
        return n != null && n > 0;
    }

    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("extensionVersion", jdbc.queryForObject("""
                SELECT COALESCE(max(extversion), '') FROM pg_extension WHERE extname = 'vector'
                """, String.class));
        out.put("hnsw1024", hasHnswIndex(1024));
        ModelProvider emb = models.active(ModelTypes.EMBEDDING);
        ModelProvider rerank = models.active(ModelTypes.RERANKER);
        out.put("embeddingModel", emb == null ? null : Map.of(
                "id", emb.getId(),
                "name", emb.getName(),
                "baseUrl", emb.getBaseUrl(),
                "model", emb.getChatModel(),
                "dim", emb.getDim() == null ? props.getDefaultDim() : emb.getDim(),
                "maxTokens", emb.getMaxTokens() == null ? props.getDefaultMaxTokens() : emb.getMaxTokens()));
        out.put("rerankModel", rerank == null ? null : Map.of(
                "id", rerank.getId(),
                "name", rerank.getName(),
                "baseUrl", rerank.getBaseUrl(),
                "model", rerank.getChatModel()));
        out.put("flags", Map.of(
                "mode", props.getMode(),
                "lexical", props.isLexicalEnabled(),
                "semantic", props.isSemanticEnabled(),
                "structured", props.isStructuredEnabled(),
                "fusion", props.getFusionMode(),
                "rerank", props.isRerankEnabled(),
                // 归一化只有一份实现（SearchParams）：这里多构造一个 18 字段的不可变 record
                // 换掉一份会漂移的副本。本方法是配置页请求，不在热路径上。
                "gate", SearchParams.of(props).normalizedGateMode()));
        return out;
    }
}
