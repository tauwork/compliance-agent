package com.pcmvp.policy.search;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索层运维入口：状态、词面全量重建、嵌入重建/补跑、验收检查。
 * <p>仅内网运维使用；当前项目没有鉴权，不要暴露到公网。
 */
@RestController
@RequestMapping("/api/search")
public class SearchAdminController {

    private final SearchModelService modelService;
    private final EmbeddingJobService jobs;
    private final EmbeddingWorker worker;
    private final ChunkIndexer indexer;
    private final JdbcTemplate jdbc;

    public SearchAdminController(SearchModelService modelService, EmbeddingJobService jobs,
                                 EmbeddingWorker worker, ChunkIndexer indexer, JdbcTemplate jdbc) {
        this.modelService = modelService;
        this.jobs = jobs;
        this.worker = worker;
        this.indexer = indexer;
        this.jdbc = jdbc;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>(modelService.status());
        out.put("jobs", jobs.stats());
        return out;
    }

    @GetMapping("/jobs")
    public Map<String, Object> jobStats() {
        return jobs.stats();
    }

    @PostMapping("/text/backfill")
    public Map<String, Object> backfillText(@RequestParam(defaultValue = "false") boolean dryRun) {
        return indexer.backfillSearchText(dryRun);
    }

    @PostMapping("/embeddings/rebuild")
    public Map<String, Object> rebuild(@RequestParam(required = false) Long policyId) {
        int n = policyId == null ? jobs.enqueueAll() : jobs.enqueuePolicy(policyId);
        return Map.of("enqueued", n, "policyId", policyId == null ? "all" : policyId);
    }

    @PostMapping("/embeddings/run")
    public Map<String, Object> run(@RequestParam(defaultValue = "32") int limit) {
        return worker.runOnce(limit);
    }

    /** §8.2 数据完整性验收：逐条返回 ok / 明细。 */
    @GetMapping("/verify")
    public Map<String, Object> verify() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("check1_search_text_non_empty", check("""
                SELECT count(*) FROM policy_chunk
                WHERE enabled AND (search_text IS NULL OR btrim(search_text) = '')
                """, 0));
        out.put("check2_chunk_has_embedding", check("""
                SELECT count(*) FROM policy_chunk c
                WHERE c.enabled AND c.unit_type IN ('clause','table','preamble','paragraph')
                  AND NOT EXISTS (SELECT 1 FROM policy_chunk_embedding e WHERE e.chunk_id = c.id)
                """, 0));
        out.put("check3_part_no_contiguous", check("""
                SELECT count(*) FROM (
                  SELECT chunk_id, model_id, count(*) n, min(part_no) lo, max(part_no) hi
                  FROM policy_chunk_embedding GROUP BY chunk_id, model_id
                ) t WHERE lo <> 1 OR hi <> n
                """, 0));
        out.put("check4_orphan_embedding", check("""
                SELECT count(*) FROM policy_chunk_embedding e
                LEFT JOIN policy_chunk c ON c.id = e.chunk_id WHERE c.id IS NULL
                """, 0));
        out.put("check5_stale_embedding", check("""
                SELECT count(*) FROM policy_chunk_embedding e
                WHERE e.content_hash <> encode(sha256(e.embed_text::bytea), 'hex')
                """, 0));
        out.put("check5_note", "sha256('') 返回空串，空 embed_text 不应存在；此检查覆盖所有向量行");
        out.put("extensionVersion", jdbc.queryForObject(
                "SELECT COALESCE(max(extversion), '') FROM pg_extension WHERE extname = 'vector'", String.class));
        out.put("hnsw1024", modelService.hasHnswIndex(1024));
        out.put("counts", jobs.stats());
        return out;
    }

    private Map<String, Object> check(String sql, long expected) {
        Long n = jdbc.queryForObject(sql, Long.class);
        long actual = n == null ? 0 : n;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", actual == expected);
        m.put("actual", actual);
        m.put("expected", expected);
        return m;
    }
}
