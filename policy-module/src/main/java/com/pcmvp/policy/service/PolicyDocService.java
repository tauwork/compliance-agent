package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.domain.PolicyQa;
import com.pcmvp.policy.ingest.AnchorIndex;
import com.pcmvp.policy.ingest.AnchorService;
import com.pcmvp.policy.ingest.BlockCodec;
import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.model.DocLocator;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.mapper.PolicyQaMapper;
import com.pcmvp.policy.search.ChunkIndexer;
import com.pcmvp.policy.structure.Hashes;
import com.pcmvp.policy.structure.PolicyStructureService;
import com.pcmvp.policy.structure.StructureProperties;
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
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 政策文档的分片与问答。分片按「第X条」切开，没有条款号时按段落切。
 * 问答从分片标题和正文生成，人工录入的问答在重新生成时保留。
 * <p>分片切完会把每片回贴到原文位置（页码/行号），供详情页与问答溯源；
 * 定位失败只丢锚点，不影响分片本身。
 */
@Service
public class PolicyDocService {

    private static final Logger log = LoggerFactory.getLogger(PolicyDocService.class);
    private static final Pattern CLAUSE_START = Pattern.compile("(?m)(?=第[一二三四五六七八九十百零]+条)");
    private static final Pattern THEME = Pattern.compile("第[一二三四五六七八九十百零]+条[（(]([^）)]+)[）)]");

    private final PolicyMapper policyMapper;
    private final PolicyChunkMapper chunkMapper;
    private final PolicyQaMapper qaMapper;
    private final ClauseMapper clauseMapper;
    private final AnchorService anchors;
    private final BlockCodec codec;
    private final IngestProperties props;
    private final StructureProperties structureProps;
    private final PolicyStructureService structureService;
    private final ChunkIndexer indexer;

    public PolicyDocService(PolicyMapper policyMapper, PolicyChunkMapper chunkMapper, PolicyQaMapper qaMapper,
                            ClauseMapper clauseMapper, AnchorService anchors, BlockCodec codec,
                            IngestProperties props, StructureProperties structureProps,
                            PolicyStructureService structureService, ChunkIndexer indexer) {
        this.policyMapper = policyMapper;
        this.chunkMapper = chunkMapper;
        this.qaMapper = qaMapper;
        this.clauseMapper = clauseMapper;
        this.anchors = anchors;
        this.codec = codec;
        this.props = props;
        this.structureProps = structureProps;
        this.structureService = structureService;
        this.indexer = indexer;
    }

    @Transactional
    public List<PolicyChunk> chunks(Long policyId) {
        requirePolicy(policyId);
        List<PolicyChunk> rows = listChunks(policyId);
        if (rows.isEmpty() && chunkMapper.selectCount(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, policyId)) == 0) {
            rebuild(policyId);
            rows = listChunks(policyId);
        }
        return rows;
    }

    /**
     * 重建：v2 开关打开时走结构层（clause + chunk 双写、upsert 软失效）；
     * 关闭时保持旧实现，行为完全不变，便于灰度与回滚。
     */
    @Transactional
    public List<PolicyChunk> rebuild(Long policyId) {
        if (!structureProps.isEnabled()) {
            return rebuildLegacy(policyId);
        }
        requirePolicy(policyId);
        StructuredDocument doc = structureService.build(policyId);
        PersistResult r = structureService.persist(policyId, doc, false);
        log.info("structure rebuilt policyId={} mode={} clauses={} chunks={} inserted={}/{} updated={}/{} "
                        + "obsolete={} disabled={} protected={} aiQasDeleted={}",
                policyId, doc.structureMode(), doc.clauses().size(), doc.chunks().size(),
                r.clausesInserted(), r.chunksInserted(), r.clausesUpdated(), r.chunksUpdated(),
                r.clausesObsolete(), r.chunksDisabled(), r.protectedChunks(), r.aiQasDeleted());
        return listChunks(policyId);
    }

    /** 旧实现：delete-all 后按“第X条”/空行重切。只给开关关闭时使用，v2 回填后不要再用。 */
    @Deprecated
    @Transactional
    public List<PolicyChunk> rebuildLegacy(Long policyId) {
        Policy policy = requirePolicy(policyId);
        chunkMapper.delete(new LambdaQueryWrapper<PolicyChunk>().eq(PolicyChunk::getPolicyId, policyId));
        qaMapper.update(null, new LambdaUpdateWrapper<PolicyQa>()
                .eq(PolicyQa::getPolicyId, policyId)
                .set(PolicyQa::getChunkId, null));

        // 先切分再限长：PDF 抽出的正文可能整段没有空行，单段能到几十万字（TEXT 只有 64KB）
        List<String> pieces = new ArrayList<>();
        for (String piece : split(policy.getSourceText())) {
            pieces.addAll(limitPiece(piece, props.getMaxChunkChars()));
        }

        AnchorIndex index = anchors.load(policyId);
        int seq = 1;
        int anchored = 0;
        for (String piece : pieces) {
            PolicyChunk chunk = new PolicyChunk();
            chunk.setPolicyId(policyId);
            chunk.setSeq(seq++);
            chunk.setHeading(headingOf(piece));
            chunk.setContent(piece);
            chunk.setCharCount(piece.length());
            chunk.setEnabled(true);
            chunk.setCreatedAt(LocalDateTime.now());
            DocLocator locator = index.locate(piece);
            if (locator != null) {
                chunk.setPageNo(locator.page());
                chunk.setLocator(codec.toJson(locator));
                anchored++;
            }
            chunkMapper.insert(chunk);
            indexer.index(chunk);
        }
        List<PolicyChunk> rows = listChunks(policyId);
        log.info("policy chunks rebuilt (legacy) policyId={} chunks={} anchored={} sourceType={}",
                policyId, rows.size(), anchored, policy.getSourceType());
        return rows;
    }

    @Transactional
    public PolicyChunk saveChunk(Long policyId, Long chunkId, String content, Boolean enabled) {
        PolicyChunk chunk = requireChunk(policyId, chunkId);
        if (content != null) {
            chunk.setContent(content);
            chunk.setHeading(headingOf(content));
            chunk.setCharCount(content.length());
            chunk.setContentHash(Hashes.sha256(content));
        }
        // 只要人动过，重建时就不能静默覆盖内容或重新启用
        chunk.setRevisedBy("human");
        if (enabled != null) {
            chunk.setEnabled(enabled);
        }
        chunkMapper.updateById(chunk);
        if (Boolean.TRUE.equals(chunk.getEnabled())) {
            indexer.index(chunk);
        }

        // 只有条款片才同步父条款；表格片即使挂在条款下，也不能把表格文本写回 clause.content
        boolean clauseChunk = chunk.getUnitType() == null || "clause".equals(chunk.getUnitType());
        if (content != null && chunk.getClauseId() != null && clauseChunk
                && (chunk.getPartNo() == null || chunk.getPartNo() == 1)) {
            // 条款级分片被人工修改：同步 clause，保证“检索内容”和“引用内容”一致
            Clause c = clauseMapper.selectById(chunk.getClauseId());
            if (c != null) {
                c.setContent(content);
                c.setRevisedBy("human");
                c.setContentHash(Hashes.sha256(content));
                clauseMapper.updateById(c);
            }
        } else if (content != null && chunk.getClauseId() != null && clauseChunk
                && chunk.getPartNo() > 1) {
            // 长条款子片：只改分片，父条款内容不动；B1b 检索命中该片时引用仍指向父条款，可能不完全一致
            log.warn("part chunk edited without clause sync policyId={} chunkId={} clauseId={} partNo={}",
                    policyId, chunkId, chunk.getClauseId(), chunk.getPartNo());
        }
        log.info("policy chunk saved policyId={} chunkId={} enabled={} revisedBy=human",
                policyId, chunkId, chunk.getEnabled());
        return chunk;
    }

    @Transactional
    public void deleteChunk(Long policyId, Long chunkId) {
        PolicyChunk chunk = requireChunk(policyId, chunkId);
        // 软删除：保留 QA/审计引用；重建时 human 标记会阻止重新启用
        chunk.setEnabled(false);
        chunk.setRevisedBy("human");
        chunkMapper.updateById(chunk);
        qaMapper.update(null, new LambdaUpdateWrapper<PolicyQa>()
                .eq(PolicyQa::getChunkId, chunkId)
                .set(PolicyQa::getChunkId, null));
        log.info("policy chunk disabled policyId={} chunkId={}", policyId, chunkId);
    }

    public List<PolicyQa> qas(Long policyId) {
        requirePolicy(policyId);
        return qaMapper.selectList(new LambdaQueryWrapper<PolicyQa>()
                .eq(PolicyQa::getPolicyId, policyId)
                .orderByAsc(PolicyQa::getId));
    }

    /** replace=true 时清掉 AI 生成的问答再按当前分片重写，人工问答保留。 */
    @Transactional
    public List<PolicyQa> generateQas(Long policyId, boolean replace) {
        Policy policy = requirePolicy(policyId);
        List<PolicyChunk> chunks = chunks(policyId);
        if (replace) {
            qaMapper.delete(new LambdaQueryWrapper<PolicyQa>()
                    .eq(PolicyQa::getPolicyId, policyId)
                    .eq(PolicyQa::getSource, "ai"));
        } else if (!qas(policyId).isEmpty()) {
            return qas(policyId);
        }
        for (PolicyChunk chunk : chunks) {
            if (!Boolean.TRUE.equals(chunk.getEnabled())) continue;
            String unitType = chunk.getUnitType();
            // v2 分片：章节标题只做路径上下文，前言/无条款段落不生成问答；条款片必须挂在 clause 上。
            // 旧数据 chunk_key 为空，保持原行为（按内容生成），避免开关关闭时功能回退。
            if (chunk.getChunkKey() != null) {
                if ("chapter".equals(unitType) || "section".equals(unitType)
                        || "preamble".equals(unitType) || "paragraph".equals(unitType)) {
                    continue;
                }
                if (chunk.getClauseId() == null && !"table".equals(unitType)) {
                    continue;
                }
            }
            String theme = themeOf(chunk.getHeading());
            PolicyQa qa = new PolicyQa();
            qa.setPolicyId(policyId);
            qa.setChunkId(chunk.getId());
            qa.setQuestion("《" + policy.getTitle() + "》中，" + theme + "是如何规定的？");
            qa.setAnswer(trim(chunk.getContent(), 800));
            qa.setSource("ai");
            qa.setCreatedAt(LocalDateTime.now());
            qaMapper.insert(qa);
        }
        List<PolicyQa> rows = qas(policyId);
        log.info("policy qas generated policyId={} replace={} qas={}", policyId, replace, rows.size());
        return rows;
    }

    @Transactional
    public PolicyQa addQa(Long policyId, String question, String answer) {
        requirePolicy(policyId);
        if (question == null || question.isBlank() || answer == null || answer.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "问题和答案都要填");
        }
        PolicyQa qa = new PolicyQa();
        qa.setPolicyId(policyId);
        qa.setQuestion(question.trim());
        qa.setAnswer(answer.trim());
        qa.setSource("human");
        qa.setCreatedAt(LocalDateTime.now());
        qaMapper.insert(qa);
        log.info("policy qa added policyId={} qaId={}", policyId, qa.getId());
        return qa;
    }

    @Transactional
    public void deleteQa(Long policyId, Long qaId) {
        PolicyQa qa = qaMapper.selectById(qaId);
        if (qa == null || !policyId.equals(qa.getPolicyId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "问答不存在");
        }
        qaMapper.deleteById(qaId);
        log.info("policy qa deleted policyId={} qaId={}", policyId, qaId);
    }

    /** 详情页默认只看启用中的分片；软失效的分片留库供审计，不在这里展示。 */
    private List<PolicyChunk> listChunks(Long policyId) {
        return chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, policyId)
                .eq(PolicyChunk::getEnabled, true)
                .orderByAsc(PolicyChunk::getSeq));
    }

    private Policy requirePolicy(Long id) {
        Policy p = policyMapper.selectById(id);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        return p;
    }

    private PolicyChunk requireChunk(Long policyId, Long chunkId) {
        PolicyChunk chunk = chunkMapper.selectById(chunkId);
        if (chunk == null || !policyId.equals(chunk.getPolicyId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分片不存在");
        }
        return chunk;
    }

    /** 旧切分器：仅供 {@link #rebuildLegacy} 使用；B1a 起预览与正式重建都走结构层。 */
    @Deprecated
    public static List<String> split(String text) {
        List<String> segs = new ArrayList<>();
        if (text == null || text.isBlank()) return segs;
        for (String part : CLAUSE_START.split(text)) {
            if (part != null && !part.isBlank()) segs.add(part.trim());
        }
        if (segs.size() > 1) return segs;
        List<String> paras = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        for (String line : text.split("\\n")) {
            if (line.isBlank() && buf.length() > 0) {
                paras.add(buf.toString().trim());
                buf.setLength(0);
            } else {
                buf.append(line).append('\n');
            }
        }
        if (buf.length() > 0) paras.add(buf.toString().trim());
        return paras.size() > 1 ? paras : segs;
    }

    private static String headingOf(String piece) {
        if (piece == null || piece.isBlank()) {
            return "分片";
        }
        String line = piece.lines().findFirst().orElse("分片").trim();
        return line.length() > 80 ? line.substring(0, 80) : line;
    }

    /**
     * 单段限长：优先在句号/分号/换行处断开，切点不够靠后就硬切。
     * 子串仍是原文连续片段，因此对位层照样能定位到页码。
     */
    public static List<String> limitPiece(String piece, int max) {
        if (piece == null || piece.isBlank()) {
            return List.of();
        }
        if (max <= 0 || piece.length() <= max) {
            return List.of(piece);
        }
        List<String> out = new ArrayList<>();
        int start = 0;
        while (start < piece.length()) {
            int end = Math.min(piece.length(), start + max);
            if (end < piece.length()) {
                int cut = Math.max(piece.lastIndexOf('。', end),
                        Math.max(piece.lastIndexOf('；', end), piece.lastIndexOf('\n', end)));
                if (cut > start + max / 2) {
                    end = cut + 1;
                }
            }
            String sub = piece.substring(start, end).trim();
            if (!sub.isEmpty()) {
                out.add(sub);
            }
            start = end;
        }
        return out;
    }

    private static String themeOf(String heading) {
        if (heading == null || heading.isBlank()) return "本条";
        Matcher m = THEME.matcher(heading);
        if (m.find()) return m.group(1);
        String stripped = heading.replaceFirst("^第[一二三四五六七八九十百零]+条", "").trim();
        return stripped.isBlank() ? heading : stripped;
    }

    private static String trim(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max);
    }
}
