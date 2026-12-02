package com.pcmvp.policy.search;

import com.pcmvp.llm.EmbeddingClient;
import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.structure.Hashes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 嵌入 Worker：批量 32 段、失败重试 3 次、启动补偿。
 * <p>只写 policy_chunk_embedding，不阻塞 chunk 落库；任何失败都落 last_error，不向上抛到业务线程。
 */
@Service
public class EmbeddingWorker {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingWorker.class);

    private final EmbeddingJobService jobs;
    private final PolicyChunkMapper chunkMapper;
    private final ModelConfigService models;
    private final EmbeddingClient client;
    private final JdbcTemplate jdbc;
    private final SearchProperties props;

    public EmbeddingWorker(EmbeddingJobService jobs, PolicyChunkMapper chunkMapper,
                           ModelConfigService models, EmbeddingClient client,
                           JdbcTemplate jdbc, SearchProperties props) {
        this.jobs = jobs;
        this.chunkMapper = chunkMapper;
        this.models = models;
        this.client = client;
        this.jdbc = jdbc;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${app.search.worker-delay-ms:15000}",
            initialDelayString = "${app.search.worker-initial-delay-ms:20000}")
    public void scheduledRun() {
        if (!props.isWorkerEnabled()) return;
        try {
            Map<String, Object> r = runOnce(32);
            int processed = (int) r.getOrDefault("processed", 0);
            if (processed > 0) {
                log.info("embedding worker: processed={} ok={} failed={}", processed,
                        r.get("ok"), r.get("failed"));
            }
        } catch (RuntimeException e) {
            log.warn("embedding worker run failed: {}", e.getMessage());
        }
    }

    /** 手动触发 / 测试用；返回处理统计。 */
    public Map<String, Object> runOnce(int limit) {
        Map<String, Object> out = new LinkedHashMap<>();
        jobs.recoverStale();
        List<EmbeddingJobService.Job> batch = jobs.claim(limit);
        int ok = 0;
        int failed = 0;
        String firstError = null;
        for (EmbeddingJobService.Job job : batch) {
            try {
                process(job);
                jobs.markDone(job.id());
                ok++;
            } catch (Exception e) {
                failed++;
                if (firstError == null) firstError = e.getMessage();
                jobs.markFailed(job.id(), job.attempts(), e.getMessage());
                log.debug("embedding job failed id={} chunkId={} attempts={} reason={}",
                        job.id(), job.chunkId(), job.attempts(), e.getMessage());
            }
        }
        if (failed > 0) {
            // 每次只汇总一行：TEI 未启动时 353 条任务逐条 warn 会把日志刷爆
            log.warn("embedding worker: {} job(s) failed, first reason={}", failed, firstError);
        }
        out.put("processed", batch.size());
        out.put("ok", ok);
        out.put("failed", failed);
        out.put("firstError", firstError);
        return out;
    }

    private void process(EmbeddingJobService.Job job) {
        PolicyChunk chunk = chunkMapper.selectById(job.chunkId());
        if (chunk == null || !Boolean.TRUE.equals(chunk.getEnabled())
                || chunk.getContent() == null || chunk.getContent().isBlank()) {
            // 分片已删除/禁用：清掉旧向量，任务直接完成
            jdbc.update("DELETE FROM policy_chunk_embedding WHERE chunk_id = ? AND model_id = ?",
                    job.chunkId(), job.modelId());
            return;
        }
        ModelProvider model = models.get(job.modelId());
        if (model == null || !Boolean.TRUE.equals(model.getEnabled())) {
            throw new IllegalStateException("embedding model missing or disabled: " + job.modelId());
        }
        String baseUrl = model.getBaseUrl() == null || model.getBaseUrl().isBlank()
                ? props.getEmbeddingBaseUrl() : model.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("embedding Base URL 未配置");
        }
        int maxTokens = model.getMaxTokens() == null || model.getMaxTokens() <= 0
                ? props.getDefaultMaxTokens() : model.getMaxTokens();

        List<EmbeddingSplitter.Part> parts = EmbeddingSplitter.split(
                chunk.getContent(), chunk.getHeading(), maxTokens);
        if (parts.isEmpty()) {
            jdbc.update("DELETE FROM policy_chunk_embedding WHERE chunk_id = ? AND model_id = ?",
                    job.chunkId(), job.modelId());
            return;
        }

        // 超出新 N 的旧 part 先删；part_no 连续 1..N
        jdbc.update("DELETE FROM policy_chunk_embedding WHERE chunk_id = ? AND model_id = ? AND part_no > ?",
                job.chunkId(), job.modelId(), parts.size());

        Map<Integer, String> existing = new HashMap<>();
        jdbc.query("SELECT part_no, content_hash FROM policy_chunk_embedding WHERE chunk_id = ? AND model_id = ?",
                rs -> {
                    existing.put(rs.getInt("part_no"), rs.getString("content_hash"));
                }, job.chunkId(), job.modelId());

        List<EmbeddingSplitter.Part> need = new ArrayList<>();
        List<String> needHash = new ArrayList<>();
        for (EmbeddingSplitter.Part part : parts) {
            String hash = Hashes.sha256(part.text());
            if (hash != null && !hash.equals(existing.get(part.partNo()))) {
                need.add(part);
                needHash.add(hash);
            }
        }
        if (need.isEmpty()) {
            return;
        }

        String apiKey = null;
        try {
            apiKey = models.plainKey(model.getId());
        } catch (RuntimeException ignored) {
            // 本地 TEI 允许无密钥
        }

        int batchSize = Math.max(1, Math.min(props.getEmbeddingBatchSize(), 64));
        for (int from = 0; from < need.size(); from += batchSize) {
            int to = Math.min(need.size(), from + batchSize);
            List<String> texts = need.subList(from, to).stream().map(EmbeddingSplitter.Part::text).toList();
            List<float[]> vectors = client.embedBatch(baseUrl, apiKey, texts);
            for (int i = 0; i < vectors.size(); i++) {
                EmbeddingSplitter.Part part = need.get(from + i);
                float[] vec = vectors.get(i);
                int dim = vec.length;
                jdbc.update("""
                        INSERT INTO policy_chunk_embedding
                          (chunk_id, part_no, model_id, dim, splitter_ver, embed_text,
                           content_hash, embedding)
                        VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS vector))
                        ON CONFLICT (chunk_id, part_no, model_id)
                        DO UPDATE SET dim = EXCLUDED.dim,
                                      splitter_ver = EXCLUDED.splitter_ver,
                                      embed_text = EXCLUDED.embed_text,
                                      content_hash = EXCLUDED.content_hash,
                                      embedding = EXCLUDED.embedding,
                                      created_at = now()
                        """, job.chunkId(), part.partNo(), job.modelId(), dim,
                        job.splitterVer(), part.text(), needHash.get(from + i),
                        EmbeddingClient.toPgVector(vec));
                if (model.getDim() == null || model.getDim() != dim) {
                    jdbc.update("UPDATE sys_model_provider SET dim = ? WHERE id = ?", dim, model.getId());
                    model.setDim(dim);
                }
            }
        }
        log.debug("embedding chunk done chunkId={} modelId={} parts={} embedded={}",
                job.chunkId(), job.modelId(), parts.size(), need.size());
    }
}
