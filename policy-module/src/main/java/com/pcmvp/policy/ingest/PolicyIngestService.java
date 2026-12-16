package com.pcmvp.policy.ingest;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.domain.PolicyLibrary;
import com.pcmvp.policy.domain.PolicySourceFile;
import com.pcmvp.policy.classify.LeaseSegmentDetector;
import com.pcmvp.policy.classify.PolicyScenarioDetector;
import com.pcmvp.policy.ingest.model.BlockCollector;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import com.pcmvp.policy.ingest.ocr.OcrEngine;
import com.pcmvp.policy.ingest.ocr.PolicyOcrWorker;
import com.pcmvp.policy.ingest.parser.DocumentParser;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.mapper.PolicyLibraryMapper;
import com.pcmvp.policy.mapper.PolicySourceFileMapper;
import com.pcmvp.policy.service.PolicyService;
import com.pcmvp.policy.dedup.DedupCheck;
import com.pcmvp.policy.dedup.PolicyDedupService;
import com.pcmvp.policy.dedup.PolicyDuplicateException;
import com.pcmvp.policy.structure.PlainTextBlockBuilder;
import com.pcmvp.policy.structure.PolicyStructureService;
import com.pcmvp.policy.structure.StructureQuality;
import com.pcmvp.policy.structure.model.ChunkUnit;
import com.pcmvp.policy.structure.model.StructuredDocument;
import com.pcmvp.rule.model.SegmentException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 政策多格式摄取：落盘 → 判型 → 解析 → 质量诊断 → 草稿 → 确认入库。
 * <p>生命周期是两段式的：摄取只产出 policy_source_file 草稿（fileId），确认时才创建 policy。
 * 这样 PolicyService.create() 内含的 rebuild() 全程只跑一次，避免空文本先建一次分片。
 */
@Service
public class PolicyIngestService {

    private static final Logger log = LoggerFactory.getLogger(PolicyIngestService.class);

    /** 文号，如 国资发〔2026〕3号 */
    private static final Pattern DOC_NO = Pattern.compile("[〔\\[（(]\\s*\\d{4}\\s*[〕\\]）)]\\s*\\d+\\s*号");

    private static final String OCR_QUEUE_FULL = "OCR 队列繁忙（待处理任务已达上限），请稍后重试或改为粘贴全文";

    private final PolicySourceFileMapper fileMapper;
    private final PolicyChunkMapper chunkMapper;
    private final PolicyLibraryMapper libraryMapper;
    private final PolicyService policyService;
    private final SourceFileStorage storage;
    private final FileTypeDetector detector;
    private final List<DocumentParser> parsers;
    private final BlockCodec codec;
    private final IngestProperties props;
    private final PdfPageRenderer renderer;
    private final OcrEngine ocr;
    private final PolicyOcrWorker ocrWorker;
    private final ObjectProvider<IngestAudit> auditProvider;
    private final PolicyStructureService structureService;
    private final PolicyDedupService dedupService;
    private final PolicyScenarioDetector scenarioDetector;
    private final LeaseSegmentDetector segmentDetector;

    public PolicyIngestService(PolicySourceFileMapper fileMapper, PolicyChunkMapper chunkMapper,
                               PolicyLibraryMapper libraryMapper, PolicyService policyService,
                               SourceFileStorage storage, FileTypeDetector detector,
                               List<DocumentParser> parsers, BlockCodec codec, IngestProperties props,
                               PdfPageRenderer renderer, OcrEngine ocr,
                               PolicyOcrWorker ocrWorker, ObjectProvider<IngestAudit> auditProvider,
                               PolicyStructureService structureService, PolicyDedupService dedupService,
                               PolicyScenarioDetector scenarioDetector, LeaseSegmentDetector segmentDetector) {
        this.fileMapper = fileMapper;
        this.chunkMapper = chunkMapper;
        this.libraryMapper = libraryMapper;
        this.policyService = policyService;
        this.storage = storage;
        this.detector = detector;
        this.parsers = parsers;
        this.codec = codec;
        this.props = props;
        this.renderer = renderer;
        this.ocr = ocr;
        this.ocrWorker = ocrWorker;
        this.auditProvider = auditProvider;
        this.structureService = structureService;
        this.dedupService = dedupService;
        this.scenarioDetector = scenarioDetector;
        this.segmentDetector = segmentDetector;
    }

    // ---------------- 摄取 ----------------

    public Map<String, Object> ingest(MultipartFile upload, Long libraryId, String title, String docNo,
                                      String issuer, String effectDate, String expireDate) {
        if (upload == null || upload.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要上传的文件");
        }
        assertLibrary(libraryId);
        byte[] bytes = readBytes(upload);
        if (bytes.length > props.getMaxFileSizeBytes()) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "文件超过 " + (props.getMaxFileSizeBytes() / 1024 / 1024) + "MB 上限");
        }
        String filename = upload.getOriginalFilename();
        FileKind kind = detector.detect(filename, bytes);
        rejectUnsupported(kind);
        DocumentParser parser = parserFor(kind);

        String hash = sha256(bytes);
        PolicySourceFile row = findByHash(hash, parser.parserVersion());
        boolean reused = row != null;
        if (row != null && row.getPolicyId() != null) {
            throw new IngestDuplicateException(row.getPolicyId(), row.getId());
        }
        if (row == null) {
            row = newDraft(upload, bytes, hash, kind, parser, libraryId, filename);
        } else {
            resetDraft(row, libraryId);
        }
        if (title != null && !title.isBlank()) {
            row.setDraftTitle(title.trim());
        }
        applyMeta(row, docNo, issuer, effectDate, expireDate);

        ParsedDocument doc;
        try {
            doc = parser.parse(bytes, filename, hash);
        } catch (DocumentParseException e) {
            return markFailed(row, e.getMessage(), reused);
        } catch (RuntimeException e) {
            log.warn("policy ingest parse error fileId={} reason={}", row.getId(), e.toString());
            return markFailed(row, "解析异常：" + e.getMessage(), reused);
        }

        String text = doc.text() == null ? "" : doc.text();
        List<Integer> scanned = doc.meta().scannedPages();
        BigDecimal ratio = ClauseDiagnostics.ratio(text);
        if (text.isBlank() && scanned.isEmpty()) {
            return markFailed(row, "解析后没有可用文本", reused);
        }

        // 含扫描页的文件：OCR 可用才入队，不可用一律 unsupported。
        // 混排 PDF 只取文本层会得到"看起来完整、实际缺页"的正文，缺的往往正是附件里的金额门槛，
        // 规则引擎据此出确定性判定，因此宁可拒绝导入，也不交半成品。
        boolean needOcr = !scanned.isEmpty() && ocr.available();
        if (!scanned.isEmpty() && !needOcr) {
            return markUnsupported(row, scanned, text.isBlank(), reused);
        }

        List<String> messages = new ArrayList<>();
        row.setSourceType(doc.meta().sourceType());
        row.setPageCount(doc.meta().pageCount());
        row.setCharCount(doc.meta().charCount());
        row.setClauseHintRatio(ratio);
        row.setTextContent(text.isBlank() ? null : text);
        row.setBlocksJson(text.isBlank() ? null : codec.encode(doc.blocks()));
        row.setErrorMessage(null);
        if (isBlank(row.getDraftTitle())) {
            row.setDraftTitle(deriveTitle(filename));
        }
        if (isBlank(row.getDraftDocNo())) {
            row.setDraftDocNo(suggestDocNo(text));
        }
        row.setUpdatedAt(LocalDateTime.now());

        String status;
        if (needOcr) {
            // 先落"解析中 + 已入队"：即使进程在此刻重启，草稿也不会被当成可确认
            status = PolicySourceFile.STATUS_PARSING;
            row.setParseStatus(status);
            row.setOcrState(PolicySourceFile.OCR_QUEUED);
            row.setOcrPagesTotal(scanned.size());
            row.setOcrPagesDone(0);
            row.setOcrMessage(null);
        } else {
            if (doc.meta().encodingUncertain()) {
                messages.add("编码无法确定，已按替换模式解码，请校对");
            }
            if (doc.meta().note() != null && !doc.meta().note().isBlank()) {
                messages.add(doc.meta().note());
            }
            // 按结构模式做覆盖率诊断，并比较“识别业务域”和用户选择的库。
            String structureWarning = structureCoverageWarning(text, doc.blocks(), row.getId(),
                    row.getDraftTitle(), row.getLibraryId());
            if (structureWarning != null) {
                messages.add(structureWarning);
            }
            status = messages.isEmpty() ? PolicySourceFile.STATUS_READY : PolicySourceFile.STATUS_NEEDS_REVIEW;
            row.setParseStatus(status);
            row.setOcrState(PolicySourceFile.OCR_NONE);
            row.setOcrPagesTotal(0);
            row.setOcrPagesDone(0);
            row.setOcrMessage(null);
        }
        fileMapper.updateById(row);
        // updateById 不会把 null 写回，失败原因需要显式清空
        clearError(row.getId());

        if (needOcr) {
            if (!submitOcr(row.getId())) {
                markOcrQueueFull(row);
                status = PolicySourceFile.STATUS_FAILED;
                messages.add(OCR_QUEUE_FULL);
            } else {
                messages.add(text.isBlank()
                        ? "文件没有文本层，已进入 OCR 队列（共 " + scanned.size() + " 页），识别完成后可校对确认"
                        : "第 " + joinPages(scanned) + " 页无文本层，已进入 OCR 队列，识别完成后可校对确认");
            }
        }

        log.info("policy ingest done fileId={} type={} pages={} chars={} ratio={} status={} ocr={} reused={}",
                row.getId(), row.getSourceType(), row.getPageCount(), row.getCharCount(), ratio, status,
                row.getOcrState(), reused);
        audit("INGEST", row.getId(), Map.of("sourceType", String.valueOf(row.getSourceType()),
                "parseStatus", status, "chars", doc.meta().charCount(), "reused", reused,
                "ocrState", String.valueOf(row.getOcrState())));

        Map<String, Object> view = view(row);
        view.put("reused", reused);
        view.put("message", String.join("；", messages));
        view.put("scannedPages", scanned);
        return view;
    }

    /**
     * 409 重复文件的结构化提示：政策标题、文号、知识库与入库时间。
     * <p>只在重复路径调用；政策已被删除时返回 null 字段，前端据此降级提示。
     */
    public Map<String, Object> duplicateInfo(Long policyId, Long fileId) {
        Policy p = null;
        if (policyId != null) {
            try {
                p = policyService.get(policyId);
            } catch (RuntimeException ignored) {
                // 来源文件还指向一个已删除的政策：不要让 409 变成 500，前端只展示“原政策不存在”
            }
        }
        PolicySourceFile f = fileId == null ? null : fileMapper.selectById(fileId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policyId", policyId);
        m.put("fileId", fileId);
        m.put("policyTitle", p == null ? null : p.getTitle());
        m.put("docNo", p == null ? null : p.getDocNo());
        m.put("libraryId", p == null ? null : p.getLibraryId());
        m.put("fileName", f == null ? null : f.getOriginalName());
        m.put("ingestedAt", f == null ? null : f.getUpdatedAt());
        return m;
    }

    // ---------------- 查询 ----------------

    public Map<String, Object> detail(Long fileId) {
        return view(require(fileId));
    }

    public List<Map<String, Object>> pending(Long libraryId) {
        List<PolicySourceFile> rows = fileMapper.selectList(new LambdaQueryWrapper<PolicySourceFile>()
                .isNull(PolicySourceFile::getPolicyId)
                .ne(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_CONFIRMED)
                // unsupported 无法"继续处理"（唯一出路是重新粘贴），放进待办只会误导用户点进来又卡住
                .ne(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_UNSUPPORTED)
                .eq(libraryId != null, PolicySourceFile::getLibraryId, libraryId)
                .orderByDesc(PolicySourceFile::getId)
                .last("LIMIT 20"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (PolicySourceFile row : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fileId", row.getId());
            m.put("title", isBlank(row.getDraftTitle()) ? row.getOriginalName() : row.getDraftTitle());
            m.put("parseStatus", row.getParseStatus());
            m.put("ocrState", row.getOcrState());
            m.put("sourceType", row.getSourceType());
            m.put("charCount", row.getCharCount());
            m.put("createdAt", row.getCreatedAt());
            out.add(m);
        }
        return out;
    }

    // ---------------- 校对与重解析 ----------------

    public Map<String, Object> saveText(Long fileId, Map<String, Object> body) {
        PolicySourceFile row = require(fileId);
        if (row.getPolicyId() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该文件已入库，不能再修改草稿");
        }
        if (ocrBusy(row)) {
            // OCR 还在回写正文，此时允许编辑只会被识别结果覆盖，直接拦住更诚实
            throw new ResponseStatusException(HttpStatus.CONFLICT, "OCR 识别中（"
                    + progress(row) + "），完成后才能修改正文");
        }
        Object raw = body == null ? null : body.get("text");
        if (raw != null) {
            String cleaned = BlockCollector.clean(raw.toString());
            if (cleaned.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "全文不能为空");
            }
            if (cleaned.length() > props.getMaxChars()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文本超过 " + props.getMaxChars() + " 字符上限");
            }
            boolean changed = !cleaned.equals(row.getTextContent());
            row.setTextContent(cleaned);
            row.setCharCount(cleaned.length());
            row.setErrorMessage(null);
            if (changed) {
                // 人工改写后原页码偏移不再成立，但可以按新文本重建行级锚点：
                // 页码宁可没有（诚实），行号必须还有（可用）
                row.setBlocksJson(lineBlocks(cleaned));
                BigDecimal ratio = ClauseDiagnostics.ratio(cleaned);
                row.setClauseHintRatio(ratio);
                boolean structureWarning = structureCoverageWarning(cleaned,
                        codec.decode(row.getBlocksJson()), row.getId(), row.getDraftTitle(), row.getLibraryId()) != null;
                row.setParseStatus(structureWarning
                        ? PolicySourceFile.STATUS_NEEDS_REVIEW : PolicySourceFile.STATUS_READY);
            }
        }
        if (body != null) {
            applyMeta(row, str(body.get("docNo")), str(body.get("issuer")),
                    str(body.get("effectDate")), str(body.get("expireDate")));
            String title = str(body.get("title"));
            if (title != null) {
                row.setDraftTitle(title.trim());
            }
        }
        row.setUpdatedAt(LocalDateTime.now());
        fileMapper.updateById(row);
        if (raw != null) {
            // 人工补录后旧失败原因已失效，不清掉会让用户以为还是解析失败
            clearError(row.getId());
        }
        audit("TEXT_CORRECT", row.getId(), Map.of("chars", row.getCharCount() == null ? 0 : row.getCharCount()));
        Map<String, Object> view = view(row);
        view.put("message", "已保存校对文本；页码锚点已失效，重新分片后按行定位");
        return view;
    }

    public Map<String, Object> reparse(Long fileId) {
        PolicySourceFile row = require(fileId);
        if (row.getPolicyId() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该文件已入库，如需重解析请新建版本");
        }
        if (ocrBusy(row)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "OCR 识别中（" + progress(row)
                    + "），请等待完成后再重新解析");
        }
        byte[] bytes = storage.read(row.getStoragePath());
        FileKind kind = detector.detect(row.getOriginalName(), bytes);
        rejectUnsupported(kind);
        DocumentParser parser = parserFor(kind);
        ParsedDocument doc;
        try {
            doc = parser.parse(bytes, row.getOriginalName(), row.getFileHash());
        } catch (DocumentParseException e) {
            return markFailed(row, e.getMessage(), false);
        }

        String text = doc.text() == null ? "" : doc.text();
        List<Integer> scanned = doc.meta().scannedPages();
        BigDecimal ratio = ClauseDiagnostics.ratio(text);
        boolean needOcr = !scanned.isEmpty() && ocr.available();
        if (!scanned.isEmpty() && !needOcr) {
            return markUnsupported(row, scanned, text.isBlank(), false);
        }
        if (text.isBlank()) {
            return markFailed(row, "解析后没有可用文本", false);
        }

        row.setTextContent(text.isBlank() ? null : text);
        row.setBlocksJson(text.isBlank() ? null : codec.encode(doc.blocks()));
        row.setCharCount(doc.meta().charCount());
        row.setPageCount(doc.meta().pageCount());
        row.setClauseHintRatio(ratio);
        row.setErrorMessage(null);
        row.setOcrMessage(null);
        if (needOcr) {
            row.setParseStatus(PolicySourceFile.STATUS_PARSING);
            row.setOcrState(PolicySourceFile.OCR_QUEUED);
            row.setOcrPagesTotal(scanned.size());
            row.setOcrPagesDone(0);
        } else {
            boolean structureWarning = structureCoverageWarning(text, doc.blocks(), row.getId(),
                    row.getDraftTitle(), row.getLibraryId()) != null;
            row.setParseStatus(structureWarning
                    ? PolicySourceFile.STATUS_NEEDS_REVIEW : PolicySourceFile.STATUS_READY);
            row.setOcrState(PolicySourceFile.OCR_NONE);
            row.setOcrPagesTotal(0);
            row.setOcrPagesDone(0);
        }
        row.setUpdatedAt(LocalDateTime.now());
        fileMapper.updateById(row);
        clearError(row.getId());
        if (needOcr && !submitOcr(row.getId())) {
            markOcrQueueFull(row);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, OCR_QUEUE_FULL);
        }
        audit("REPARSE", row.getId(), Map.of("parserVersion", parser.parserVersion(),
                "ocrState", String.valueOf(row.getOcrState())));
        return view(row);
    }

    /**
     * 手动重试 OCR。用于：解析失败后服务恢复、或首次上传时 OCR 未配置、后来才配上。
     * <p>已入库、已在识别中的草稿都不重复入队。
     */
    public Map<String, Object> startOcr(Long fileId) {
        PolicySourceFile row = require(fileId);
        if (row.getPolicyId() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该文件已入库，如需重新识别请新建版本");
        }
        if (!ocr.available()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ocr.unavailableReason());
        }
        if (ocrBusy(row)) {
            return view(row);
        }
        fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, fileId)
                .isNull(PolicySourceFile::getPolicyId)
                .set(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_PARSING)
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_QUEUED)
                .set(PolicySourceFile::getOcrPagesDone, 0)
                .set(PolicySourceFile::getOcrMessage, null)
                .set(PolicySourceFile::getErrorMessage, null)
                .set(PolicySourceFile::getUpdatedAt, LocalDateTime.now()));
        row.setParseStatus(PolicySourceFile.STATUS_PARSING);
        row.setOcrState(PolicySourceFile.OCR_QUEUED);
        row.setOcrPagesDone(0);
        row.setOcrMessage(null);
        row.setErrorMessage(null);
        if (!submitOcr(fileId)) {
            markOcrQueueFull(row);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, OCR_QUEUE_FULL);
        }
        audit("OCR_REQUEUE", fileId, Map.of("engine", ocr.name()));
        return view(row);
    }

    // ---------------- 确认入库 ----------------

    @Transactional
    public Map<String, Object> confirm(Long fileId) {
        return confirm(fileId, null, null);
    }

    /**
     * @param dedupReason L2/L3 命中后用户坚持入库的原因；为空表示未确认
     */
    @Transactional
    public Map<String, Object> confirm(Long fileId, String dedupReason) {
        return confirm(fileId, dedupReason, null);
    }

    /**
     * @param dedupReason           L2/L3 命中后用户坚持入库的原因；为空表示未确认
     * @param segmentOverrideReason 条线强冲突时坚持入库的原因；为空表示未确认
     */
    @Transactional
    public Map<String, Object> confirm(Long fileId, String dedupReason, String segmentOverrideReason) {
        PolicySourceFile row = require(fileId);
        if (row.getPolicyId() != null) {
            Map<String, Object> again = new LinkedHashMap<>();
            again.put("policyId", row.getPolicyId());
            again.put("alreadyConfirmed", true);
            return again;
        }
        if (PolicySourceFile.STATUS_FAILED.equals(row.getParseStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "解析失败的文件不能入库，请重解析或改为粘贴全文");
        }
        if (PolicySourceFile.STATUS_UNSUPPORTED.equals(row.getParseStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该文件含扫描页且 OCR 未启用，暂不支持导入，请改用「粘贴全文」录入");
        }
        if (ocrBusy(row)) {
            // 识别中入库等于把半份正文固化成政策，后续重识别也改不了已发布内容
            throw new ResponseStatusException(HttpStatus.CONFLICT, "OCR 识别中（" + progress(row)
                    + "），完成后才能确认入库");
        }
        String text = row.getTextContent();
        if (text == null || text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "全文为空，无法入库");
        }

        Policy p = new Policy();
        p.setLibraryId(row.getLibraryId());
        p.setTitle(isBlank(row.getDraftTitle()) ? deriveTitle(row.getOriginalName()) : row.getDraftTitle());
        p.setDocNo(row.getDraftDocNo());
        p.setIssuer(row.getDraftIssuer());
        p.setEffectDate(row.getDraftEffectDate());
        p.setExpireDate(row.getDraftExpireDate());
        p.setSourceText(text);
        p.setSourceType(row.getSourceType());
        p.setSourceFileId(row.getId());
        PolicyScenarioDetector.Detection classification = classify(row, text);
        p.setClassification(classification.policyType());

        // 跨渠道去重：上传 PDF 与粘贴全文最终都落到 policy.source_text，必须用同一套正文指纹
        DedupCheck check = dedupService.check(text, p.getDocNo(), p.getLibraryId(), null);
        if (check.blocked()) {
            // 与粘贴入库一致：拦截用 409 留痕，不写审计链（异常会回滚事务）
            throw PolicyDuplicateException.exact(check);
        }
        String reason = dedupReason == null ? null : dedupReason.trim();
        if (check.needsAck() && (reason == null || reason.isEmpty())) {
            throw PolicyDuplicateException.needsAck(check);
        }

        // 条线强冲突：内容更像另一条线时，未填写覆盖原因一律 409，避免政府政策混进集体子库
        PolicyLibrary library = row.getLibraryId() == null ? null : libraryMapper.selectById(row.getLibraryId());
        LeaseSegmentDetector.Check segmentCheck = segmentDetector.check(
                library == null ? null : library.getLeaseSegment(), p.getTitle(), text, null);
        String override = segmentOverrideReason == null ? null : segmentOverrideReason.trim();
        if ("block".equals(segmentCheck.conflict()) && (override == null || override.isEmpty())) {
            throw SegmentException.conflict("内容更像" + LeaseSegmentDetector.label(segmentCheck.detected())
                    + "，当前子库是" + LeaseSegmentDetector.label(segmentCheck.selected())
                    + "；确认无误请填写覆盖原因后入库");
        }

        // 先插政策、再回填 file.policy_id、最后 rebuild：
        // 顺序反了的话 rebuild 里的 AnchorService 按 policy_id 查不到来源文件，页码会全丢
        Policy saved = policyService.insertDraft(p);
        row.setPolicyId(saved.getId());
        row.setParseStatus(PolicySourceFile.STATUS_CONFIRMED);
        row.setUpdatedAt(LocalDateTime.now());
        fileMapper.updateById(row);
        policyService.rebuildChunks(saved.getId());

        long chunks = chunkMapper.selectCount(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, saved.getId()));
        audit("CONFIRM", row.getId(), Map.of("policyId", saved.getId(), "chars", text.length(), "chunks", chunks));
        if (check.needsAck()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("policyId", saved.getId());
            payload.put("reason", reason);
            payload.put("candidates", check.candidateIds().toString());
            payload.put("sourceType", row.getSourceType());
            audit("DEDUP_OVERRIDE", row.getId(), payload);
        }
        if ("block".equals(segmentCheck.conflict())) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("policyId", saved.getId());
            payload.put("selectedSegment", segmentCheck.selected());
            payload.put("detectedSegment", segmentCheck.detected());
            payload.put("reason", override);
            payload.put("evidence", String.join("；", segmentCheck.evidence()));
            audit("SEGMENT_OVERRIDE", row.getId(), payload);
        }
        log.info("policy ingest confirmed fileId={} policyId={} chunks={}", row.getId(), saved.getId(), chunks);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fileId", row.getId());
        out.put("policyId", saved.getId());
        out.put("chunks", chunks);
        out.put("parseStatus", PolicySourceFile.STATUS_CONFIRMED);
        return out;
    }

    public void abandon(Long fileId) {
        PolicySourceFile row = require(fileId);
        if (row.getPolicyId() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已入库的文件不能放弃，请联系管理员在政策详情页删除");
        }
        fileMapper.deleteById(fileId);
        storage.deleteQuietly(row.getStoragePath());
        audit("ABANDON", fileId, Map.of("sourceType", String.valueOf(row.getSourceType())));
        log.info("policy ingest abandoned fileId={}", fileId);
    }

    /** 已入库政策的原文件摘要。粘贴入库没有落盘文件，hasFile 为 false。 */
    public Map<String, Object> sourceMeta(Long policyId) {
        Policy policy = policyService.get(policyId);
        PolicySourceFile row = storedRow(policy);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sourceType", policy.getSourceType() == null ? "paste" : policy.getSourceType());
        m.put("hasFile", row != null);
        if (row != null) {
            m.put("originalName", row.getOriginalName());
            m.put("mimeType", row.getMimeType());
            m.put("sizeBytes", row.getSizeBytes());
            m.put("pageCount", row.getPageCount());
        }
        return m;
    }

    /** 已落盘的原文件；粘贴入库或文件缺失时返回 404。 */
    public PolicySourceFile storedFile(Long policyId) {
        PolicySourceFile row = storedRow(policyService.get(policyId));
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "这份政策没有原文件");
        }
        return row;
    }

    public Path sourcePath(PolicySourceFile row) {
        return storage.resolve(row.getStoragePath());
    }

    private PolicySourceFile storedRow(Policy policy) {
        if (policy.getSourceFileId() == null) {
            return null;
        }
        PolicySourceFile row = fileMapper.selectById(policy.getSourceFileId());
        if (row == null || row.getStoragePath() == null || row.getStoragePath().isBlank()) {
            return null;
        }
        return row;
    }

    // ---------------- 原页预览 ----------------

    public byte[] pageImage(Long fileId, int pageNo) {
        PolicySourceFile row = require(fileId);
        if (!"pdf".equals(row.getSourceType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅 PDF 支持原页预览");
        }
        return renderer.render(storage.read(row.getStoragePath()), pageNo);
    }

    // ---------------- 内部 ----------------

    private Map<String, Object> view(PolicySourceFile row) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fileId", row.getId());
        m.put("policyId", row.getPolicyId());
        m.put("parseStatus", row.getParseStatus());
        m.put("sourceType", row.getSourceType());
        m.put("originalName", row.getOriginalName());
        m.put("pageCount", row.getPageCount());
        m.put("charCount", row.getCharCount());
        m.put("clauseHintRatio", row.getClauseHintRatio());
        m.put("parserVersion", row.getParserVersion());
        m.put("errorMessage", row.getErrorMessage());
        m.put("ocrState", row.getOcrState());
        m.put("ocrEngine", row.getOcrEngine());
        m.put("ocrPagesTotal", row.getOcrPagesTotal());
        m.put("ocrPagesDone", row.getOcrPagesDone());
        m.put("ocrConfidence", row.getOcrConfidence());
        m.put("ocrMessage", row.getOcrMessage());
        m.put("message", progressMessage(row));
        m.put("text", row.getTextContent());
        m.put("title", row.getDraftTitle());
        m.put("docNo", row.getDraftDocNo());
        m.put("issuer", row.getDraftIssuer());
        m.put("effectDate", row.getDraftEffectDate());
        m.put("expireDate", row.getDraftExpireDate());
        m.put("storageAvailable", row.getStoragePath() != null);
        PreviewResult preview = preview(row);
        m.put("preview", preview.items());
        m.put("previewTotal", preview.total());
        m.put("structureMode", preview.mode());
        m.put("previewWarnings", preview.warnings());
        m.put("classification", preview.detection().policyType());
        m.put("primaryDomains", preview.detection().primaryDomains());
        m.put("domainStats", preview.detection().domainStats());
        m.put("classificationSource", preview.detection().source());
        m.put("classificationConfidence", preview.detection().confidence());
        List<String> classificationWarnings = new ArrayList<>(preview.detection().warnings());
        Long effectiveLibraryId = row.getLibraryId();
        if (row.getPolicyId() != null) {
            try {
                Policy linked = policyService.get(row.getPolicyId());
                if (linked.getLibraryId() != null) {
                    effectiveLibraryId = linked.getLibraryId();
                }
            } catch (RuntimeException ignored) {
                // 政策已删除时沿用草稿库，不让详情接口 500
            }
        }
        String conflict = classificationConflict(preview.detection(), effectiveLibraryId);
        if (conflict != null) {
            classificationWarnings.add(conflict);
        }
        m.put("classificationWarnings", classificationWarnings);
        m.putAll(segmentInfo(row.getDraftTitle(), row.getTextContent(), effectiveLibraryId));
        return m;
    }

    /** 条线预览：当前子库条线、检测结果、冲突级别与依据。 */
    private Map<String, Object> segmentInfo(String title, String text, Long libraryId) {
        PolicyLibrary library = libraryId == null ? null : libraryMapper.selectById(libraryId);
        String selected = library == null ? null : library.getLeaseSegment();
        LeaseSegmentDetector.Check check = segmentDetector.check(selected, title, text, null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("leaseSegment", check.selected());
        m.put("detectedSegment", check.detected());
        m.put("segmentConflict", check.conflict());
        m.put("segmentWarnings", check.warnings());
        m.put("segmentEvidence", check.evidence());
        return m;
    }

    private boolean ocrBusy(PolicySourceFile row) {
        String state = row.getOcrState();
        return PolicySourceFile.OCR_QUEUED.equals(state) || PolicySourceFile.OCR_RUNNING.equals(state);
    }

    private String progress(PolicySourceFile row) {
        int done = row.getOcrPagesDone() == null ? 0 : row.getOcrPagesDone();
        int total = row.getOcrPagesTotal() == null ? 0 : row.getOcrPagesTotal();
        return total > 0 ? done + " / " + total + " 页" : "正在准备";
    }

    /** 轮询接口没有单独的 message，这里按状态合成一句可读提示，前端直接展示 */
    private String progressMessage(PolicySourceFile row) {
        String state = row.getOcrState();
        if (PolicySourceFile.OCR_QUEUED.equals(state)) {
            return "已进入 OCR 队列，等待识别";
        }
        if (PolicySourceFile.OCR_RUNNING.equals(state)) {
            return "OCR 识别中：" + progress(row);
        }
        if (PolicySourceFile.OCR_FAILED.equals(state)) {
            return isBlank(row.getErrorMessage()) ? "OCR 识别失败，请重试" : row.getErrorMessage();
        }
        if (PolicySourceFile.OCR_DONE.equals(state)) {
            return row.getOcrMessage();
        }
        return null;
    }

    /** 入队失败（线程池满）返回 false，由调用方把状态落成"可重试的失败" */
    private boolean submitOcr(Long fileId) {
        try {
            ocrWorker.run(fileId);
            return true;
        } catch (RejectedExecutionException e) {
            log.warn("ocr queue full fileId={}", fileId);
            return false;
        }
    }

    private void markOcrQueueFull(PolicySourceFile row) {
        fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, row.getId())
                .isNull(PolicySourceFile::getPolicyId)
                .set(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_FAILED)
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_FAILED)
                .set(PolicySourceFile::getErrorMessage, OCR_QUEUE_FULL)
                .set(PolicySourceFile::getUpdatedAt, LocalDateTime.now()));
        row.setParseStatus(PolicySourceFile.STATUS_FAILED);
        row.setOcrState(PolicySourceFile.OCR_FAILED);
        row.setErrorMessage(OCR_QUEUE_FULL);
    }

    /** 图片落盘扩展名：原样保存，不做转码，因此按真实类型命名，避免扩展名与内容不符 */
    private String storageExt(FileKind kind, String filename) {
        if (kind != FileKind.IMAGE) {
            return kind.ext();
        }
        String name = filename == null ? "" : filename.toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return "jpg";
        }
        for (String ext : List.of("webp", "gif", "bmp", "tif", "tiff")) {
            if (name.endsWith("." + ext)) {
                return ext;
            }
        }
        return "png";
    }

    public Map<String, Object> previewText(String text) {
        return previewText(text, null, null);
    }

    /**
     * 粘贴入库前的结构预览：不落库、不建草稿，与文件摄取预览共用同一套 StructureScanner。
     * <p>返回字段与摄取预览保持一致（previewTotal/structureMode/previewWarnings），
     * 同时附带 L1/L2/L3 去重结果，前端可在确认入库前提示。
     */
    public Map<String, Object> previewText(String text, String docNo, Long libraryId) {
        return previewText(text, docNo, libraryId, null);
    }

    public Map<String, Object> previewText(String text, String docNo, Long libraryId, String title) {
        if (text == null || text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "全文不能为空");
        }
        if (text.length() > props.getMaxChars()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文本超过 " + props.getMaxChars() + " 字符上限");
        }
        // 不做字符清洗：预览必须和 create() 实际入库的 sourceText 完全一致，否则偏移与分片会失真
        StructuredDocument doc = structureService.buildPreview(text, PlainTextBlockBuilder.build(text), 0L);
        PreviewResult preview = shape(doc, title, libraryId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("charCount", text.length());
        m.put("clauseCount", doc.clauses().size());
        m.put("chunkCount", doc.chunks().size());
        m.put("clauseHintRatio", ClauseDiagnostics.ratio(text));
        m.put("preview", preview.items());
        m.put("previewTotal", preview.total());
        m.put("structureMode", preview.mode());
        m.put("previewWarnings", preview.warnings());
        m.put("classification", preview.detection().policyType());
        m.put("primaryDomains", preview.detection().primaryDomains());
        m.put("domainStats", preview.detection().domainStats());
        m.put("classificationSource", preview.detection().source());
        m.put("classificationConfidence", preview.detection().confidence());
        List<String> classificationWarnings = new ArrayList<>(preview.detection().warnings());
        String conflict = classificationConflict(preview.detection(), libraryId);
        if (conflict != null) {
            classificationWarnings.add(conflict);
        }
        m.put("classificationWarnings", classificationWarnings);
        m.putAll(segmentInfo(title, text, libraryId));
        m.put("dedup", dedupService.check(text, docNo, libraryId, null).toMap());
        return m;
    }

    /**
     * 预览与实际入库同一口径：都走 PolicyStructureService 的 StructureScanner。
     * <p>这是 CHUNK-03 的关键——预览如果还按旧 split() 切，用户会看到“预览 X 片、入库 Y 片”。
     */
    /** 确认入库时落政策级分类；预览与正式解析共用同一套检测。 */
    private PolicyScenarioDetector.Detection classify(PolicySourceFile row, String text) {
        List<DocBlock> blocks = codec.decode(row.getBlocksJson());
        StructuredDocument doc = structureService.buildPreview(text, blocks, row.getId());
        return scenarioDetector.detect(row.getDraftTitle(),
                PolicyScenarioDetector.fromUnits(doc.clauses()));
    }

    private PreviewResult preview(PolicySourceFile row) {
        String text = row.getTextContent();
        if (text == null || text.isBlank()) {
            return new PreviewResult(List.of(), 0, "EMPTY", List.of(),
                    PolicyScenarioDetector.Detection.empty());
        }
        List<DocBlock> blocks = codec.decode(row.getBlocksJson());
        return shape(structureService.buildPreview(text, blocks, row.getId()),
                row.getDraftTitle(), row.getLibraryId());
    }

    private PreviewResult shape(StructuredDocument doc, String title, Long libraryId) {
        List<Map<String, Object>> out = new ArrayList<>();
        int limit = Math.min(8, doc.chunks().size());
        for (int i = 0; i < limit; i++) {
            ChunkUnit u = doc.chunks().get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("seq", i + 1);
            item.put("heading", u.heading());
            item.put("page", u.page() == null ? "" : u.page());
            item.put("chars", u.charCount());
            item.put("unitType", u.unitType());
            out.add(item);
        }
        PolicyScenarioDetector.Detection detection = scenarioDetector.detect(title,
                PolicyScenarioDetector.fromUnits(doc.clauses()));
        return new PreviewResult(out, doc.chunks().size(), doc.structureMode(), doc.warnings(), detection);
    }

    private record PreviewResult(List<Map<String, Object>> items, int total,
                                 String mode, List<String> warnings,
                                 PolicyScenarioDetector.Detection detection) {
    }

    /**
     * 结构覆盖率兜底：只靠 clauseHintRatio 会把“只认出 6 条、剩下 59 条没认出来”判成 100%。
     * <p>正文有足够多的“第X条”候选，但结构层切出的 clause 明显少于候选时，返回可读警告。
     * 检查失败不影响摄取主流程，只记日志。
     */
    private String structureCoverageWarning(String text, List<DocBlock> blocks, Long fileId,
                                            String title, Long libraryId) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            StructuredDocument preview = structureService.buildPreview(text, blocks,
                    fileId == null ? 0L : fileId);
            String structureWarning = StructureQuality.warning(preview, text);
            if (structureWarning != null) {
                return structureWarning;
            }
            PolicyScenarioDetector.Detection detection = scenarioDetector.detect(title,
                    PolicyScenarioDetector.fromUnits(preview.clauses()));
            return classificationConflict(detection, libraryId);
        } catch (RuntimeException e) {
            log.warn("structure coverage check failed fileId={} reason={}", fileId, e.toString());
            return null;
        }
    }

    private String classificationConflict(PolicyScenarioDetector.Detection detection, Long libraryId) {
        if (detection == null || libraryId == null) {
            return null;
        }
        PolicyLibrary library = libraryMapper.selectById(libraryId);
        if (library == null) {
            return null;
        }
        String selected = library.getScenario();
        if (selected == null || selected.isBlank()) {
            if ("composite".equals(detection.policyType())
                    && !library.getName().contains("综合")) {
                return "系统识别为综合政策（" + domainsLabel(detection.primaryDomains())
                        + "），建议先按“综合政策/待归类”归档，再按条款业务域生成规则";
            }
            return null;
        }
        if ("composite".equals(detection.policyType())) {
            return "系统识别为综合政策（" + domainsLabel(detection.primaryDomains())
                    + "），当前选择“" + library.getName() + "”会漏掉其他业务域的规则，建议改到“综合政策/待归类”";
        }
        if (detection.primaryDomains().size() == 1) {
            String detected = detection.primaryDomains().get(0);
            if (!selected.equals(detected)) {
                return "内容更像“" + PolicyScenarioDetector.label(detected) + "”，当前选择“"
                        + library.getName() + "”，请确认归类是否正确";
            }
        } else if (detection.primaryDomains().isEmpty()) {
            return "正文未检测到“" + PolicyScenarioDetector.label(selected)
                    + "”相关内容，当前库可能归类不准确，建议改到“待归类/综合政策”";
        }
        return null;
    }

    private static String domainsLabel(List<String> domains) {
        if (domains == null || domains.isEmpty()) {
            return "未识别";
        }
        return domains.stream().map(PolicyScenarioDetector::label)
                .reduce((a, b) -> a + " + " + b).orElse("未识别");
    }

    /** 人工改写后按行重建块：页码不再可靠（所以留空），行号仍准确 */
    private String lineBlocks(String text) {
        BlockCollector collector = new BlockCollector(props.getMaxChars());
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            collector.add(lines[i], DocBlock.KIND_LINE, null, i + 1, null, null);
        }
        return codec.encode(collector.build(null).blocks());
    }

    private PolicySourceFile newDraft(MultipartFile upload, byte[] bytes, String hash, FileKind kind,
                                      DocumentParser parser, Long libraryId, String filename) {
        PolicySourceFile row = new PolicySourceFile();
        row.setFileHash(hash);
        row.setParserVersion(parser.parserVersion());
        row.setStoragePath(storage.save(bytes, hash, storageExt(kind, filename)));
        row.setOriginalName(truncate(filename, 255));
        row.setMimeType(truncate(upload.getContentType(), 64));
        row.setSizeBytes((long) bytes.length);
        row.setSourceType(parser.sourceType(kind));
        row.setLibraryId(libraryId);
        row.setParseStatus(PolicySourceFile.STATUS_PARSING);
        row.setDraftTitle(deriveTitle(filename));
        row.setCreatedAt(LocalDateTime.now());
        row.setUpdatedAt(LocalDateTime.now());
        fileMapper.insert(row);
        return row;
    }

    private void resetDraft(PolicySourceFile row, Long libraryId) {
        fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, row.getId())
                .set(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_PARSING)
                .set(PolicySourceFile::getErrorMessage, null)
                // 复用草稿时必须把上一轮的 OCR 痕迹清干净，否则进度条会停在旧数字上
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_NONE)
                .set(PolicySourceFile::getOcrEngine, null)
                .set(PolicySourceFile::getOcrPagesTotal, 0)
                .set(PolicySourceFile::getOcrPagesDone, 0)
                .set(PolicySourceFile::getOcrMessage, null)
                .set(PolicySourceFile::getOcrConfidence, null)
                .set(PolicySourceFile::getOcrStartedAt, null)
                .set(PolicySourceFile::getOcrFinishedAt, null)
                .set(libraryId != null, PolicySourceFile::getLibraryId, libraryId));
        row.setParseStatus(PolicySourceFile.STATUS_PARSING);
        row.setErrorMessage(null);
        row.setOcrState(PolicySourceFile.OCR_NONE);
        row.setOcrEngine(null);
        row.setOcrPagesTotal(0);
        row.setOcrPagesDone(0);
        row.setOcrMessage(null);
        row.setOcrConfidence(null);
        if (libraryId != null) {
            row.setLibraryId(libraryId);
        }
    }

    private Map<String, Object> markFailed(PolicySourceFile row, String message, boolean reused) {
        String msg = truncate(message == null ? "解析失败" : message, 500);
        fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, row.getId())
                .set(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_FAILED)
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_NONE)
                .set(PolicySourceFile::getErrorMessage, msg));
        row.setParseStatus(PolicySourceFile.STATUS_FAILED);
        row.setOcrState(PolicySourceFile.OCR_NONE);
        row.setErrorMessage(msg);
        log.warn("policy ingest failed fileId={} reason={}", row.getId(), msg);
        audit("FAILED", row.getId(), Map.of("reason", msg));
        Map<String, Object> view = view(row);
        view.put("reused", reused);
        view.put("message", msg);
        return view;
    }

    /**
     * 暂不支持：文件含扫描页（纯图片、扫描件 PDF，或混排 PDF 的部分页），而 OCR 未启用。
     * <p>与 {@link #markFailed} 的区别只在语义：failed 让用户以为"再试一次可能就好了"，
     * unsupported 明确告诉他此路当前不通、请改用粘贴全文。两者都不是"可确认"状态。
     */
    private Map<String, Object> markUnsupported(PolicySourceFile row, List<Integer> scanned,
                                                boolean noTextLayer, boolean reused) {
        String msg = noTextLayer
                ? "暂不支持扫描件与图片（本系统 OCR 未启用），请改用「粘贴全文」录入完整正文"
                : "该文件第 " + joinPages(scanned) + " 页没有文本层，OCR 未启用；"
                  + "只导入其余页会造成正文缺段，因此暂不支持导入，请改用「粘贴全文」录入";
        msg = truncate(msg, 500);
        fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, row.getId())
                .set(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_UNSUPPORTED)
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_NONE)
                .set(PolicySourceFile::getErrorMessage, msg));
        row.setParseStatus(PolicySourceFile.STATUS_UNSUPPORTED);
        row.setOcrState(PolicySourceFile.OCR_NONE);
        row.setErrorMessage(msg);
        // 与 failed 分开记，便于日后统计"如果开了 OCR 能接住多少件"
        audit("UNSUPPORTED", row.getId(), Map.of("scannedPages", scanned.size(),
                "noTextLayer", noTextLayer));
        log.info("policy ingest unsupported fileId={} scannedPages={} noTextLayer={}",
                row.getId(), scanned.size(), noTextLayer);
        Map<String, Object> view = view(row);
        view.put("reused", reused);
        view.put("message", msg);
        view.put("scannedPages", scanned);
        return view;
    }

    private void clearError(Long fileId) {
        fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, fileId)
                .set(PolicySourceFile::getErrorMessage, null));
    }

    private PolicySourceFile findByHash(String hash, String parserVersion) {
        return fileMapper.selectOne(new LambdaQueryWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getFileHash, hash)
                .eq(PolicySourceFile::getParserVersion, parserVersion)
                .last("LIMIT 1"));
    }

    private PolicySourceFile require(Long fileId) {
        PolicySourceFile row = fileId == null ? null : fileMapper.selectById(fileId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "摄取记录不存在");
        }
        return row;
    }

    private void rejectUnsupported(FileKind kind) {
        if (kind == FileKind.ENCRYPTED) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "不支持加密文档，请取消密码后另存为 .docx 再上传");
        }
        if (kind == FileKind.LEGACY_DOC) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "不支持或无法识别该二进制 Office 格式（可能是 .xls / .ppt 或损坏文件），"
                            + "请另存为 .docx 或 .pdf 后上传");
        }
        if (kind == FileKind.UNKNOWN) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "无法识别的文件格式，当前支持带文本层的 .pdf / .docx / .doc / .rtf / .md / .txt；"
                            + "扫描件与图片暂不支持，请把正文复制后用「粘贴全文」录入");
        }
    }

    private DocumentParser parserFor(FileKind kind) {
        for (DocumentParser parser : parsers) {
            if (parser.supports(kind)) {
                return parser;
            }
        }
        throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "没有可用的解析器处理该文件");
    }

    private void assertLibrary(Long libraryId) {
        if (libraryId == null) {
            return;
        }
        PolicyLibrary lib = libraryMapper.selectById(libraryId);
        if (lib == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "子库不存在");
        }
    }

    private byte[] readBytes(MultipartFile upload) {
        try {
            return upload.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "读取上传文件失败");
        }
    }

    private void applyMeta(PolicySourceFile row, String docNo, String issuer, String effectDate, String expireDate) {
        if (!isBlank(docNo)) {
            row.setDraftDocNo(truncate(docNo.trim(), 64));
        }
        if (!isBlank(issuer)) {
            row.setDraftIssuer(truncate(issuer.trim(), 128));
        }
        if (!isBlank(effectDate)) {
            row.setDraftEffectDate(parseDate(effectDate));
        }
        if (!isBlank(expireDate)) {
            row.setDraftExpireDate(parseDate(expireDate));
        }
    }

    private LocalDate parseDate(String raw) {
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "日期格式应为 YYYY-MM-DD：" + raw);
        }
    }

    private String suggestDocNo(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = DOC_NO.matcher(text.length() > 500 ? text.substring(0, 500) : text);
        return m.find() ? truncate(m.group().replaceAll("\\s", ""), 64) : null;
    }

    private String deriveTitle(String filename) {
        if (filename == null || filename.isBlank()) {
            return "未命名政策";
        }
        String name = filename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.trim();
        return truncate(name.isEmpty() ? "未命名政策" : name, 120);
    }

    private String joinPages(List<Integer> pages) {
        if (pages.size() <= 6) {
            StringBuilder buf = new StringBuilder();
            for (Integer p : pages) {
                if (buf.length() > 0) {
                    buf.append('、');
                }
                buf.append(p);
            }
            return buf.toString();
        }
        return pages.get(0) + " 等 " + pages.size() + " 页";
    }

    private void audit(String action, Long fileId, Map<String, Object> payload) {
        IngestAudit sink = auditProvider.getIfAvailable();
        if (sink == null) {
            return;
        }
        try {
            sink.record(action, fileId, payload);
        } catch (Exception e) {
            log.warn("摄取审计写入失败 action={} fileId={} reason={}", action, fileId, e.getMessage());
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("计算文件哈希失败", e);
        }
    }

    private static String str(Object raw) {
        return raw == null ? null : raw.toString();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
