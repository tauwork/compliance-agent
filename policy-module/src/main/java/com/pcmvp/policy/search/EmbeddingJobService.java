package com.pcmvp.policy.search;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.llm.ModelTypes;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.structure.Hashes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 嵌入任务表：入队、领取、状态统计与启动补偿。
 * <p>写入不阻塞：嵌入失败不影响 chunk 落库，只降低语义通道覆盖率。
 */
@Service
public class EmbeddingJobService {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingJobService.class);

    private static final int MAX_ATTEMPTS = 3;
    private static final String PENDING = "pending";
    private static final String RUNNING = "running";
    private static final String DONE = "done";
    private static final String FAILED = "failed";

    private final JdbcTemplate jdbc;
    private final PolicyChunkMapper chunkMapper;
    private final ModelConfigService models;
    private final SearchProperties props;

    public EmbeddingJobService(JdbcTemplate jdbc, PolicyChunkMapper chunkMapper,
                               ModelConfigService models, SearchProperties props) {
        this.jdbc = jdbc;
        this.chunkMapper = chunkMapper;
        this.models = models;
        this.props = props;
    }

    public record Job(long id, long chunkId, long modelId, String splitterVer,
                      String contentHash, int attempts) {
    }

    /** chunk 写入后入队；没有默认 embedding 模型或已禁用时静默跳过。 */
    public void enqueue(PolicyChunk chunk) {
        if (chunk == null || chunk.getId() == null || chunk.getContent() == null
                || chunk.getContent().isBlank() || !Boolean.TRUE.equals(chunk.getEnabled())) {
            return;
        }
        ModelProvider model = activeEmbedding();
        if (model == null) {
            return;
        }
        int count = enqueue(chunk, model);
        if (count > 0) {
            log.debug("embedding job enqueued chunkId={} modelId={}", chunk.getId(), model.getId());
        }
    }

    public int enqueueChunk(Long chunkId) {
        PolicyChunk chunk = chunkMapper.selectById(chunkId);
        if (chunk == null) return 0;
        ModelProvider model = activeEmbedding();
        if (model == null) return 0;
        return enqueue(chunk, model);
    }

    public int enqueuePolicy(Long policyId) {
        ModelProvider model = activeEmbedding();
        if (model == null) {
            log.warn("enqueue embeddings skipped: no active EMBEDDING model");
            return 0;
        }
        List<PolicyChunk> chunks = chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, policyId)
                .eq(PolicyChunk::getEnabled, true));
        int n = 0;
        for (PolicyChunk c : chunks) {
            n += enqueue(c, model);
        }
        log.info("embedding jobs enqueued policyId={} modelId={} jobs={}", policyId, model.getId(), n);
        return n;
    }

    public int enqueueAll() {
        ModelProvider model = activeEmbedding();
        if (model == null) {
            log.warn("enqueue embeddings skipped: no active EMBEDDING model");
            return 0;
        }
        List<PolicyChunk> chunks = chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getEnabled, true)
                .in(PolicyChunk::getUnitType, List.of("clause", "table", "preamble", "paragraph")));
        int n = 0;
        for (PolicyChunk c : chunks) {
            n += enqueue(c, model);
        }
        log.info("embedding jobs enqueued all modelId={} chunks={} jobs={}", model.getId(), chunks.size(), n);
        return n;
    }

    public ModelProvider activeEmbedding() {
        ModelProvider p = models.active(ModelTypes.EMBEDDING);
        if (p != null && p.getDim() == null) {
            p.setDim(props.getDefaultDim());
        }
        if (p != null && p.getMaxTokens() == null) {
            p.setMaxTokens(props.getDefaultMaxTokens());
        }
        return p;
    }

    private int enqueue(PolicyChunk chunk, ModelProvider model) {
        String hash = contentHash(chunk);
        int maxTokens = maxTokens(model);
        String splitter = EmbeddingSplitter.splitterVersion(maxTokens);
        return jdbc.update("""
                INSERT INTO embedding_job (chunk_id, model_id, splitter_ver, content_hash, status)
                VALUES (?, ?, ?, ?, 'pending')
                ON CONFLICT (chunk_id, model_id, content_hash)
                DO UPDATE SET status = CASE
                        WHEN embedding_job.status IN ('done', 'failed') THEN 'pending'
                        ELSE embedding_job.status
                    END,
                    splitter_ver = EXCLUDED.splitter_ver,
                    attempts = CASE
                        WHEN embedding_job.status IN ('done', 'failed') THEN 0
                        ELSE embedding_job.attempts
                    END,
                    last_error = NULL,
                    updated_at = now()
                """, chunk.getId(), model.getId(), splitter, hash);
    }

    public static String contentHash(PolicyChunk chunk) {
        if (chunk.getContent() == null) return "";
        return Hashes.sha256(chunk.getContent());
    }

    private static int maxTokens(ModelProvider model) {
        return model.getMaxTokens() == null || model.getMaxTokens() <= 0 ? 512 : model.getMaxTokens();
    }

    /** running 超过 10 分钟视为进程中断，置回 pending。 */
    public int recoverStale() {
        return jdbc.update("""
                UPDATE embedding_job
                SET status = 'pending', attempts = 0,
                    last_error = 'recovered after timeout', updated_at = now()
                WHERE status = 'running' AND updated_at < now() - interval '10 minutes'
                """);
    }

    /** 领取一批任务；SKIP LOCKED 允许多实例并行。 */
    public List<Job> claim(int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return jdbc.query("""
                UPDATE embedding_job
                SET status = 'running', attempts = attempts + 1, updated_at = now()
                WHERE id IN (
                    SELECT id FROM embedding_job
                    WHERE status = 'pending' AND attempts < ?
                      -- 指数退避：15s / 30s / 60s，重试 3 次
                      AND (attempts = 0
                           OR updated_at < now() - (interval '15 seconds' * power(2, attempts)))
                    ORDER BY id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                )
                RETURNING id, chunk_id, model_id, splitter_ver, content_hash, attempts
                """, (rs, i) -> new Job(rs.getLong("id"), rs.getLong("chunk_id"),
                rs.getLong("model_id"), rs.getString("splitter_ver"),
                rs.getString("content_hash"), rs.getInt("attempts")), MAX_ATTEMPTS, n);
    }

    public void markDone(long jobId) {
        jdbc.update("UPDATE embedding_job SET status = ?, last_error = NULL, updated_at = now() WHERE id = ?",
                DONE, jobId);
    }

    public void markFailed(long jobId, int attempts, String error) {
        String msg = error == null ? "unknown" : error;
        if (msg.length() > 500) msg = msg.substring(0, 500);
        String next = attempts >= MAX_ATTEMPTS ? FAILED : PENDING;
        jdbc.update("UPDATE embedding_job SET status = ?, last_error = ?, updated_at = now() WHERE id = ?",
                next, msg, jobId);
    }

    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String status : List.of(PENDING, RUNNING, DONE, FAILED)) {
            out.put(status, count("SELECT count(*) FROM embedding_job WHERE status = ?", status));
        }
        out.put("total", count("SELECT count(*) FROM embedding_job"));
        out.put("enabledChunks", count("SELECT count(*) FROM policy_chunk WHERE enabled"));
        out.put("embeddedChunks", count("""
                SELECT count(DISTINCT e.chunk_id) FROM policy_chunk_embedding e
                JOIN policy_chunk c ON c.id = e.chunk_id WHERE c.enabled
                """));
        out.put("embeddingRows", count("SELECT count(*) FROM policy_chunk_embedding"));
        return out;
    }

    private long count(String sql, Object... args) {
        Long v = jdbc.queryForObject(sql, Long.class, args);
        return v == null ? 0 : v;
    }
}
