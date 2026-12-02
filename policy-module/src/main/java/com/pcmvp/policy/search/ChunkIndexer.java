package com.pcmvp.policy.search;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 分片索引写入点：search_text + 嵌入任务入队。
 * <p>所有 chunk insert/update 必须经过这里，否则那条 chunk 永远召不回来且不报错。
 * 验收条件之一是“所有 enabled chunk 的 search_text 非空”。
 */
@Service
public class ChunkIndexer {

    private static final Logger log = LoggerFactory.getLogger(ChunkIndexer.class);

    private final PolicyChunkMapper chunkMapper;
    private final ChunkTokenizer tokenizer;
    private final EmbeddingJobService jobs;
    private final SearchProperties props;

    public ChunkIndexer(PolicyChunkMapper chunkMapper, ChunkTokenizer tokenizer,
                        EmbeddingJobService jobs, SearchProperties props) {
        this.chunkMapper = chunkMapper;
        this.tokenizer = tokenizer;
        this.jobs = jobs;
        this.props = props;
    }

    public String buildSearchText(String heading, String clauseNo, String content) {
        return tokenizer.buildSearchText(heading, clauseNo, content);
    }

    /** chunk 落库后调用：刷新词面索引 + 入队嵌入。失败只记日志，不影响主流程。 */
    public void index(PolicyChunk chunk) {
        index(chunk, null);
    }

    /** clauseNo 参与召回（如“第八条”），但只有结构层知道；旧调用可传 null。 */
    public void index(PolicyChunk chunk, String clauseNo) {
        if (chunk == null || chunk.getId() == null) return;
        try {
            String text = buildSearchText(chunk.getHeading(), clauseNo, chunk.getContent());
            chunk.setSearchText(text);
            chunkMapper.update(null, new LambdaUpdateWrapper<PolicyChunk>()
                    .eq(PolicyChunk::getId, chunk.getId())
                    .set(PolicyChunk::getSearchText, text));
        } catch (RuntimeException e) {
            log.warn("search_text index failed chunkId={}: {}", chunk.getId(), e.getMessage());
        }
        try {
            jobs.enqueue(chunk);
        } catch (RuntimeException e) {
            log.warn("embedding enqueue failed chunkId={}: {}", chunk.getId(), e.getMessage());
        }
    }

    /** 只刷新 search_text，不入队嵌入（内容未变、仅元数据变化时用）。 */
    public void indexTextOnly(PolicyChunk chunk, String clauseNo) {
        if (chunk == null || chunk.getId() == null) return;
        try {
            String text = buildSearchText(chunk.getHeading(), clauseNo, chunk.getContent());
            chunk.setSearchText(text);
            chunkMapper.update(null, new LambdaUpdateWrapper<PolicyChunk>()
                    .eq(PolicyChunk::getId, chunk.getId())
                    .set(PolicyChunk::getSearchText, text));
        } catch (RuntimeException e) {
            log.warn("search_text index failed chunkId={}: {}", chunk.getId(), e.getMessage());
        }
    }

    /** 只补 search_text，不入队嵌入；用于词典变更后的全量重建。 */
    public Map<String, Object> backfillSearchText(boolean dryRun) {
        List<PolicyChunk> rows = chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getEnabled, true)
                .orderByAsc(PolicyChunk::getId));
        int total = rows.size();
        int changed = 0;
        int empty = 0;
        for (PolicyChunk c : rows) {
            String text = buildSearchText(c.getHeading(), null, c.getContent());
            if (text == null || text.isBlank()) {
                empty++;
            }
            if (!Objects.equals(text, c.getSearchText())) {
                changed++;
                if (!dryRun) {
                    chunkMapper.update(null, new LambdaUpdateWrapper<PolicyChunk>()
                            .eq(PolicyChunk::getId, c.getId())
                            .set(PolicyChunk::getSearchText, text));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dryRun", dryRun);
        out.put("total", total);
        out.put("changed", changed);
        out.put("empty", empty);
        if (!dryRun) {
            log.info("search_text backfill done total={} changed={} empty={}", total, changed, empty);
        }
        return out;
    }

    /** 启动补偿：只补空值，不重写已有索引，避免每次启动都全表更新。 */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!props.isTextBackfillOnStartup()) return;
        try {
            List<PolicyChunk> missing = chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                    .eq(PolicyChunk::getEnabled, true)
                    .and(w -> w.isNull(PolicyChunk::getSearchText).or().eq(PolicyChunk::getSearchText, "")));
            if (missing.isEmpty()) return;
            int updated = 0;
            for (PolicyChunk c : missing) {
                String text = buildSearchText(c.getHeading(), null, c.getContent());
                chunkMapper.update(null, new LambdaUpdateWrapper<PolicyChunk>()
                        .eq(PolicyChunk::getId, c.getId())
                        .set(PolicyChunk::getSearchText, text));
                jobs.enqueue(c);
                updated++;
            }
            log.info("search_text startup backfill done updated={}", updated);
        } catch (RuntimeException e) {
            log.warn("search_text startup backfill failed: {}", e.getMessage());
        }
    }
}
