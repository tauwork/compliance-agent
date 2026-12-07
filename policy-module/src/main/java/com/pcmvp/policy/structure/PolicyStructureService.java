package com.pcmvp.policy.structure;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.domain.PolicyQa;
import com.pcmvp.policy.domain.PolicySourceFile;
import com.pcmvp.policy.ingest.BlockCodec;
import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.parser.PdfTextNoiseCleaner;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.mapper.PolicyQaMapper;
import com.pcmvp.policy.mapper.PolicySourceFileMapper;
import com.pcmvp.policy.search.ChunkIndexer;
import com.pcmvp.policy.structure.model.ChunkUnit;
import com.pcmvp.policy.structure.model.ClauseUnit;
import com.pcmvp.policy.structure.model.PersistResult;
import com.pcmvp.policy.structure.model.StructuredDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 政策结构层：一篇文档只解析一次，clause 与 policy_chunk 由同一份结构派生。
 * <p>build 是纯解析（dry-run 与正式重建共用）；persist 在事务内 upsert + 软失效，
 * 不 delete-all，保证分片 ID 稳定、历史引用不断链。
 */
@Service
public class PolicyStructureService {

    private static final Logger log = LoggerFactory.getLogger(PolicyStructureService.class);

    private final PolicyMapper policyMapper;
    private final PolicySourceFileMapper fileMapper;
    private final BlockCodec codec;
    private final ClauseMapper clauseMapper;
    private final PolicyChunkMapper chunkMapper;
    private final PolicyQaMapper qaMapper;
    private final IngestProperties props;
    private final ChunkIndexer indexer;

    public PolicyStructureService(PolicyMapper policyMapper, PolicySourceFileMapper fileMapper,
                                  BlockCodec codec, ClauseMapper clauseMapper,
                                  PolicyChunkMapper chunkMapper, PolicyQaMapper qaMapper,
                                  IngestProperties props, ChunkIndexer indexer) {
        this.policyMapper = policyMapper;
        this.fileMapper = fileMapper;
        this.codec = codec;
        this.clauseMapper = clauseMapper;
        this.chunkMapper = chunkMapper;
        this.qaMapper = qaMapper;
        this.props = props;
        this.indexer = indexer;
    }

    /** 纯解析，不写库；dry-run 与正式重建共用。 */
    public StructuredDocument build(Long policyId) {
        Policy p = requirePolicy(policyId);
        String text = p.getSourceText();
        List<DocBlock> blocks = loadBlocks(p);
        // 存量 PDF 的 source_text / blocks_json 可能还带着旧页脚；
        // rebuild 入口再洗一次，才能在不重新上传的情况下修复 clause 与 chunk。
        if ("pdf".equalsIgnoreCase(p.getSourceType())) {
            PdfTextNoiseCleaner.Cleaned cleaned = PdfTextNoiseCleaner.clean(text, blocks);
            text = cleaned.text();
            blocks = cleaned.blocks();
        }
        return scan(policyId, text, blocks);
    }

    /**
     * 摄取预览用：还没有 policy 时，用文件草稿的 text + blocks 直接构建结构。
     * tempPolicyId 只用于生成 clauseKey/chunkKey，不落库。
     */
    public StructuredDocument buildPreview(String text, List<DocBlock> blocks, Long tempPolicyId) {
        List<DocBlock> input = blocks == null || blocks.isEmpty()
                ? PlainTextBlockBuilder.build(text) : blocks;
        return scan(tempPolicyId == null ? 0L : tempPolicyId, text, input);
    }

    private StructuredDocument scan(Long id, String text, List<DocBlock> blocks) {
        StructureScanner.ScanResult r = new StructureScanner(text, blocks,
                props.getMaxChunkChars(), id, codec).scan();
        return new StructuredDocument(r.mode(), r.clauses(), r.chunks(), r.warnings());
    }

    private List<DocBlock> loadBlocks(Policy p) {
        String text = p.getSourceText();
        if (p.getSourceFileId() != null) {
            PolicySourceFile file = fileMapper.selectById(p.getSourceFileId());
            if (file != null && text != null && text.equals(file.getTextContent())
                    && file.getBlocksJson() != null) {
                List<DocBlock> blocks = codec.decode(file.getBlocksJson());
                if (!blocks.isEmpty()) {
                    return blocks;
                }
            }
        }
        // 粘贴政策，或人工改过正文导致 blocks 偏移失效：按行重建
        return PlainTextBlockBuilder.build(text);
    }

    // ---------------- 写入 ----------------

    @Transactional
    public PersistResult persist(Long policyId, StructuredDocument doc, boolean dryRun) {
        if (dryRun) {
            return PersistResult.dryRun(doc);
        }
        Policy policy = requirePolicy(policyId);
        List<String> warnings = new ArrayList<>(doc.warnings());
        // 原文为空时不做“全量未匹配→obsolete”：那会把还挂着规则/义务的条款整批标失效
        if (policy.getSourceText() == null || policy.getSourceText().isBlank()) {
            warnings.add("policy sourceText is blank: skip structure persist");
            return new PersistResult(0, 0, 0, 0, 0, 0, 0, 0, warnings);
        }

        // 1. clause upsert
        List<Clause> existingClauses = clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                .eq(Clause::getPolicyId, policyId)
                .orderByAsc(Clause::getId));
        Map<String, Clause> clauseByKey = new LinkedHashMap<>();
        List<Clause> legacyClauses = new ArrayList<>();
        for (Clause c : existingClauses) {
            if (c.getClauseKey() != null && !c.getClauseKey().isBlank()) {
                clauseByKey.putIfAbsent(c.getClauseKey(), c);
            } else {
                legacyClauses.add(c);
            }
        }

        int clausesInserted = 0;
        int clausesUpdated = 0;
        int clausesObsolete = 0;
        int chunksInserted = 0;
        int chunksUpdated = 0;
        int chunksDisabled = 0;
        int protectedChunks = 0;
        Set<Long> matchedClauseIds = new HashSet<>();
        Set<Long> humanClauseIds = new HashSet<>();
        Map<String, Long> keyToId = new LinkedHashMap<>();

        for (ClauseUnit u : doc.clauses()) {
            Clause c = clauseByKey.get(u.clauseKey());
            if (c == null) {
                c = takeLegacyClause(legacyClauses, u.clauseNo());
            }
            boolean human;
            if (c == null) {
                human = false;
                c = new Clause();
                c.setPolicyId(policyId);
                c.setClauseKey(u.clauseKey());
                c.setClauseNo(u.clauseNo());
                c.setTitle(truncate(u.title(), 255));
                c.setContent(u.content());
                c.setPath(truncate(u.path(), 500));
                c.setPageNo(u.page());
                c.setLocator(u.locator());
                c.setContentHash(u.contentHash());
                c.setStatus("active");
                c.setRevisedBy("ai");
                c.setCreatedAt(LocalDateTime.now());
                clauseMapper.insert(c);
                clausesInserted++;
            } else {
                human = "human".equals(c.getRevisedBy());
                matchedClauseIds.add(c.getId());
                c.setClauseKey(u.clauseKey());
                c.setClauseNo(u.clauseNo());
                c.setStatus("active");
                c.setTitle(truncate(u.title(), 255));
                c.setPath(truncate(u.path(), 500));
                c.setPageNo(u.page());
                c.setLocator(u.locator());
                if (human) {
                    if (!Objects.equals(c.getContent(), u.content())) {
                        warnings.add("clause human revised, keep content: " + c.getClauseNo());
                    }
                } else {
                    c.setContent(u.content());
                    c.setContentHash(u.contentHash());
                }
                clauseMapper.updateById(c);
                clausesUpdated++;
            }
            if (human) {
                humanClauseIds.add(c.getId());
            }
            keyToId.put(u.clauseKey(), c.getId());
        }

        for (Clause c : existingClauses) {
            if (matchedClauseIds.contains(c.getId()) || "obsolete".equals(c.getStatus())) {
                continue;
            }
            clauseMapper.update(null, new LambdaUpdateWrapper<Clause>()
                    .eq(Clause::getId, c.getId())
                    .set(Clause::getStatus, "obsolete"));
            clausesObsolete++;
        }

        // 2. chunk upsert
        List<PolicyChunk> existingChunks = chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, policyId)
                .orderByAsc(PolicyChunk::getId));
        Map<String, PolicyChunk> chunkByKey = new LinkedHashMap<>();
        List<PolicyChunk> legacyChunks = new ArrayList<>();
        Map<Long, String> oldContent = new HashMap<>();
        for (PolicyChunk k : existingChunks) {
            oldContent.put(k.getId(), k.getContent());
            if (k.getChunkKey() != null && !k.getChunkKey().isBlank()) {
                chunkByKey.putIfAbsent(k.getChunkKey(), k);
            } else {
                legacyChunks.add(k);
            }
        }

        Set<Long> matchedChunkIds = new HashSet<>();
        int seq = 0;
        for (ChunkUnit u : doc.chunks()) {
            seq++;
            Long clauseId = u.clauseKey() == null ? null : keyToId.get(u.clauseKey());
            if ("clause".equals(u.unitType()) && clauseId == null) {
                warnings.add("chunk without clause: " + u.chunkKey());
            }
            PolicyChunk k = chunkByKey.get(u.chunkKey());
            if (k == null) {
                k = takeLegacyChunk(legacyChunks, clauseId, u);
            }
            if (k == null) {
                k = new PolicyChunk();
                k.setPolicyId(policyId);
                k.setSeq(seq);
                k.setChunkKey(u.chunkKey());
                k.setClauseId(clauseId);
                k.setUnitType(u.unitType());
                k.setPartNo(u.partNo());
                k.setHeading(truncate(u.heading(), 255));
                k.setContent(u.content());
                k.setCharCount(u.charCount());
                k.setPath(truncate(u.path(), 500));
                k.setPageNo(u.page());
                k.setLocator(u.locator());
                k.setRevisedBy("ai");
                k.setContentHash(u.contentHash());
                k.setEnabled(u.citable());
                k.setCreatedAt(LocalDateTime.now());
                chunkMapper.insert(k);
                chunksInserted++;
                indexer.index(k, u.clauseNo());
            } else {
                matchedChunkIds.add(k.getId());
                boolean human = "human".equals(k.getRevisedBy())
                        || (clauseId != null && humanClauseIds.contains(clauseId));
                k.setSeq(seq);
                k.setChunkKey(u.chunkKey());
                k.setClauseId(clauseId);
                k.setUnitType(u.unitType());
                k.setPartNo(u.partNo());
                k.setPath(truncate(u.path(), 500));
                k.setPageNo(u.page());
                k.setLocator(u.locator());
                if (human) {
                    if (!Objects.equals(k.getContent(), u.content())) {
                        protectedChunks++;
                        warnings.add("chunk human revised, keep content: " + k.getHeading());
                    }
                    // 保留 content/contentHash/heading/enabled，只更新归属与定位元数据
                } else {
                    k.setHeading(truncate(u.heading(), 255));
                    k.setContent(u.content());
                    k.setCharCount(u.charCount());
                    k.setContentHash(u.contentHash());
                    k.setEnabled(u.citable());
                }
                boolean contentChanged = !Objects.equals(oldContent.get(k.getId()), k.getContent());
                chunkMapper.updateById(k);
                chunksUpdated++;
                // 内容没变就不重嵌；但 clauseNo/heading 变了也要刷新词面索引
                if (contentChanged) {
                    indexer.index(k, u.clauseNo());
                } else {
                    indexer.indexTextOnly(k, u.clauseNo());
                }
            }
        }

        for (PolicyChunk k : existingChunks) {
            if (matchedChunkIds.contains(k.getId()) || !Boolean.TRUE.equals(k.getEnabled())) {
                continue;
            }
            chunkMapper.update(null, new LambdaUpdateWrapper<PolicyChunk>()
                    .eq(PolicyChunk::getId, k.getId())
                    .set(PolicyChunk::getEnabled, false));
            chunksDisabled++;
        }

        // 3. QA 清理：AI 问答随内容变化/分片失效删除；人工问答保留正文
        int aiQasDeleted = cleanupQas(policyId, oldContent);
        warnings.addAll(assertConsistency(policyId));

        log.info("structure persisted policyId={} mode={} clauses={}/{} inserted={}/{} updated={}/{} "
                        + "obsolete={} disabled={} protected={} aiQasDeleted={}",
                policyId, doc.structureMode(), doc.clauses().size(), doc.chunks().size(),
                clausesInserted, chunksInserted, clausesUpdated, chunksUpdated,
                clausesObsolete, chunksDisabled, protectedChunks, aiQasDeleted);
        return new PersistResult(clausesInserted, clausesUpdated, clausesObsolete,
                chunksInserted, chunksUpdated, chunksDisabled, protectedChunks,
                aiQasDeleted, warnings);
    }

    private Clause takeLegacyClause(List<Clause> legacy, String clauseNo) {
        String normalized = StructureScanner.normalizeNo(clauseNo);
        for (int i = 0; i < legacy.size(); i++) {
            Clause c = legacy.get(i);
            if (normalized.equals(StructureScanner.normalizeNo(c.getClauseNo()))) {
                legacy.remove(i);
                return c;
            }
        }
        return null;
    }

    /**
     * 旧分片没有 chunk_key：优先按 (clause_id, part_no) 匹配，其次按内容精确匹配。
     * 匹配不到就软失效，避免把旧片误挂到新条款。
     */
    private PolicyChunk takeLegacyChunk(List<PolicyChunk> legacy, Long clauseId, ChunkUnit u) {
        if (clauseId != null) {
            for (int i = 0; i < legacy.size(); i++) {
                PolicyChunk k = legacy.get(i);
                int partNo = k.getPartNo() == null ? 1 : k.getPartNo();
                if (clauseId.equals(k.getClauseId()) && partNo == u.partNo()) {
                    legacy.remove(i);
                    return k;
                }
            }
        }
        for (int i = 0; i < legacy.size(); i++) {
            PolicyChunk k = legacy.get(i);
            if (Objects.equals(k.getContent(), u.content())) {
                legacy.remove(i);
                return k;
            }
        }
        return null;
    }

    private int cleanupQas(Long policyId, Map<Long, String> oldContent) {
        List<PolicyQa> qas = qaMapper.selectList(new LambdaQueryWrapper<PolicyQa>()
                .eq(PolicyQa::getPolicyId, policyId));
        Map<Long, PolicyChunk> current = new HashMap<>();
        for (PolicyChunk k : chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, policyId))) {
            current.put(k.getId(), k);
        }
        int deleted = 0;
        for (PolicyQa qa : qas) {
            if (qa.getChunkId() == null) {
                continue;
            }
            PolicyChunk k = current.get(qa.getChunkId());
            boolean gone = k == null || !Boolean.TRUE.equals(k.getEnabled());
            boolean changed = k != null && oldContent.get(k.getId()) != null
                    && !oldContent.get(k.getId()).equals(k.getContent());
            if ("ai".equals(qa.getSource())) {
                if (gone || changed) {
                    qaMapper.deleteById(qa.getId());
                    deleted++;
                }
            } else if (gone) {
                // 人工问答保留正文，只断开已失效分片
                qaMapper.update(null, new LambdaUpdateWrapper<PolicyQa>()
                        .eq(PolicyQa::getId, qa.getId())
                        .set(PolicyQa::getChunkId, null));
            }
        }
        return deleted;
    }

    /** 一致性检查只记 warning，不抛异常：一条脏数据不应阻塞整篇重建。 */
    private List<String> assertConsistency(Long policyId) {
        List<String> warnings = new ArrayList<>();
        List<Clause> clauses = clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                .eq(Clause::getPolicyId, policyId));
        List<PolicyChunk> chunks = chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, policyId));
        Map<Long, Clause> clauseById = new HashMap<>();
        for (Clause c : clauses) {
            clauseById.put(c.getId(), c);
        }
        Set<Long> enabledClauseIds = new HashSet<>();
        int orphanClauseChunks = 0;
        int notSubstring = 0;
        for (PolicyChunk k : chunks) {
            if (k.getClauseId() != null && Boolean.TRUE.equals(k.getEnabled())) {
                enabledClauseIds.add(k.getClauseId());
            }
            if ("clause".equals(k.getUnitType()) && k.getClauseId() == null) {
                orphanClauseChunks++;
            }
            if ("clause".equals(k.getUnitType()) && k.getClauseId() != null
                    && !"human".equals(k.getRevisedBy())) {
                Clause c = clauseById.get(k.getClauseId());
                if (c != null && c.getContent() != null && k.getContent() != null
                        && !"human".equals(c.getRevisedBy())
                        && !c.getContent().contains(k.getContent())) {
                    notSubstring++;
                }
            }
        }
        int noChunk = 0;
        for (Clause c : clauses) {
            if ("active".equals(c.getStatus())
                    && c.getContent() != null && !c.getContent().isBlank()
                    && !enabledClauseIds.contains(c.getId())) {
                noChunk++;
            }
        }
        if (noChunk > 0) {
            warnings.add("consistency: " + noChunk + " active clause(s) without enabled chunk");
        }
        if (orphanClauseChunks > 0) {
            warnings.add("consistency: " + orphanClauseChunks + " clause chunk(s) without clause_id");
        }
        if (notSubstring > 0) {
            warnings.add("consistency: " + notSubstring + " clause chunk(s) not substring of clause content");
        }
        Set<Long> chunkIds = new HashSet<>();
        for (PolicyChunk k : chunks) {
            chunkIds.add(k.getId());
        }
        long qaOrphans = qaMapper.selectList(new LambdaQueryWrapper<PolicyQa>()
                        .eq(PolicyQa::getPolicyId, policyId)).stream()
                .filter(q -> q.getChunkId() != null && !chunkIds.contains(q.getChunkId()))
                .count();
        if (qaOrphans > 0) {
            warnings.add("consistency: " + qaOrphans + " qa(s) point to missing chunk");
        }
        return warnings;
    }

    private Policy requirePolicy(Long id) {
        Policy p = id == null ? null : policyMapper.selectById(id);
        if (p == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        }
        return p;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
