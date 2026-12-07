package com.pcmvp.policy.ingest.ocr;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.PolicySourceFile;
import com.pcmvp.policy.ingest.BlockCodec;
import com.pcmvp.policy.ingest.ClauseDiagnostics;
import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.FileTypeDetector;
import com.pcmvp.policy.ingest.IngestAudit;
import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.PdfPageRenderer;
import com.pcmvp.policy.ingest.SourceFileStorage;
import com.pcmvp.policy.ingest.TextNormalizer;
import com.pcmvp.policy.ingest.model.BlockCollector;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import com.pcmvp.policy.ingest.parser.PdfPageScanner;
import com.pcmvp.policy.ingest.parser.PdfTextNoiseCleaner;
import com.pcmvp.policy.mapper.PolicySourceFileMapper;
import com.pcmvp.policy.structure.PolicyStructureService;
import com.pcmvp.policy.structure.StructureQuality;
import com.pcmvp.policy.structure.model.StructuredDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OCR 异步执行器：逐页识别 → 合并全文 → 回写草稿。
 * <p>为什么必须异步：100 页扫描件逐页调用 OCR 是分钟级，HTTP 请求扛不住，前端也会超时。
 * 因此上传只做"文本层快路径 + 入队"，识别过程通过 ocr_state / ocr_pages_done 暴露进度。
 * <p>合并顺序固定为页码升序，块带 page，下游分片与条款的页码锚点因此不需要额外补偿。
 */
@Component
public class PolicyOcrWorker {

    private static final Logger log = LoggerFactory.getLogger(PolicyOcrWorker.class);

    private final PolicySourceFileMapper fileMapper;
    private final SourceFileStorage storage;
    private final FileTypeDetector detector;
    private final PdfPageScanner scanner;
    private final PdfPageRenderer renderer;
    private final OcrEngine engine;
    private final OcrProperties ocrProps;
    private final IngestProperties props;
    private final BlockCodec codec;
    private final ObjectProvider<IngestAudit> auditProvider;
    private final PolicyStructureService structureService;

    public PolicyOcrWorker(PolicySourceFileMapper fileMapper, SourceFileStorage storage,
                           FileTypeDetector detector, PdfPageScanner scanner, PdfPageRenderer renderer,
                           OcrEngine engine, OcrProperties ocrProps, IngestProperties props,
                           BlockCodec codec, ObjectProvider<IngestAudit> auditProvider,
                           PolicyStructureService structureService) {
        this.fileMapper = fileMapper;
        this.storage = storage;
        this.detector = detector;
        this.scanner = scanner;
        this.renderer = renderer;
        this.engine = engine;
        this.ocrProps = ocrProps;
        this.props = props;
        this.codec = codec;
        this.auditProvider = auditProvider;
        this.structureService = structureService;
    }

    @Async(OcrAsyncConfig.EXECUTOR)
    public void run(Long fileId) {
        execute(fileId);
    }

    /** 包一层便于单测直接调用；@Async 只对跨 bean 调用生效 */
    void execute(Long fileId) {
        PolicySourceFile row = fileMapper.selectById(fileId);
        if (row == null || row.getPolicyId() != null) {
            return;
        }
        if (!claim(fileId)) {
            log.info("ocr skip: not queued fileId={}", fileId);
            return;
        }
        audit("OCR_START", fileId, Map.of("engine", engine.name()));
        long begin = System.currentTimeMillis();
        try {
            byte[] bytes = storage.read(row.getStoragePath());
            FileKind kind = detector.detect(row.getOriginalName(), bytes);
            Plan plan = plan(kind, bytes);
            if (plan.needOcr().size() > ocrProps.getMaxPages()) {
                throw new OcrException("需 OCR 共 " + plan.needOcr().size() + " 页，超过上限 "
                        + ocrProps.getMaxPages() + " 页，请拆分后上传");
            }
            update(fileId, w -> w.set(PolicySourceFile::getOcrPagesTotal, plan.needOcr().size())
                    .set(PolicySourceFile::getOcrPagesDone, 0));

            Map<Integer, String> texts = new LinkedHashMap<>(plan.textPages());
            List<Integer> emptyPages = new ArrayList<>();
            double confSum = 0;
            int confCount = 0;
            int done = 0;
            for (Integer page : plan.needOcr()) {
                if (cancelled(fileId)) {
                    log.info("ocr cancelled fileId={} atPage={}", fileId, page);
                    return;
                }
                byte[] image = kind == FileKind.PDF ? renderer.render(bytes, page, ocrProps.getDpi()) : toPng(bytes);
                OcrResult result = engine.recognize(image, "page-" + page + ".png");
                // OCR 引擎通常输出标准汉字，但不同引擎对全角空格/兼容字符处理不一致；
                // 这里统一一次，保证与文本层 PDF 走同一套结构识别。
                String text = TextNormalizer.normalize(result.text() == null ? "" : result.text());
                texts.put(page, text);
                if (text.isBlank()) {
                    emptyPages.add(page);
                }
                if (result.confidence() != null) {
                    confSum += result.confidence();
                    confCount++;
                }
                done++;
                int doneNow = done;
                update(fileId, w -> w.set(PolicySourceFile::getOcrPagesDone, doneNow));
            }
            finish(fileId, kind == FileKind.PDF, plan.pageCount(), plan.needOcr().size(), texts, emptyPages,
                    confCount == 0 ? null : confSum / confCount);
            log.info("ocr done fileId={} pages={} costMs={}", fileId, plan.pageCount(),
                    System.currentTimeMillis() - begin);
        } catch (Exception e) {
            String message = e instanceof OcrException ? e.getMessage()
                    : "OCR 处理异常：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            fail(fileId, message);
            log.warn("ocr failed fileId={} reason={}", fileId, message);
        }
    }

    // ---------------- 计划与结果 ----------------

    private record Plan(int pageCount, Map<Integer, String> textPages, List<Integer> needOcr) {
    }

    private Plan plan(FileKind kind, byte[] bytes) {
        if (kind == FileKind.IMAGE) {
            // 单张图片就是"一页扫描件"，没有文本层可复用
            return new Plan(1, Map.of(), List.of(1));
        }
        if (kind != FileKind.PDF) {
            throw new OcrException("该文件类型不支持 OCR：" + kind);
        }
        PdfPageScanner.Scan scan = scanner.scan(bytes);
        Map<Integer, String> textPages = new LinkedHashMap<>();
        for (PdfPageScanner.PageText page : scan.pages()) {
            textPages.put(page.pageNo(), page.text());
        }
        return new Plan(scan.pageCount(), textPages, scan.scannedPages());
    }

    private void finish(Long fileId, boolean cleanPdfNoise, int pageCount, int ocrPagesTotal,
                        Map<Integer, String> texts, List<Integer> emptyPages, Double confidence) {
        BlockCollector collector = new BlockCollector(props.getMaxChars());
        for (int page = 1; page <= pageCount; page++) {
            String text = texts.get(page);
            if (text == null || text.isBlank()) {
                continue;
            }
            if (!collector.isEmpty()) {
                // 页间空块 → 全文留空行，保住 split() 的段落回退
                collector.add("", DocBlock.KIND_PAGE_BREAK, page, null, null, null);
            }
            collector.add(text, DocBlock.KIND_PAGE, page, null, null, null);
        }
        if (collector.isEmpty()) {
            throw new OcrException("OCR 未识别出文字，请改用可复制文字的版本，或「改为粘贴全文」");
        }
        ParsedDocument raw = collector.build(null);
        // 纯图片不是分页文档，不做页眉页脚跨页判断；PDF（含混排）与文本层共用清洗规则。
        PdfTextNoiseCleaner.Cleaned cleaned = cleanPdfNoise
                ? PdfTextNoiseCleaner.clean(raw.text(), raw.blocks())
                : new PdfTextNoiseCleaner.Cleaned(raw.text(), raw.blocks());
        String text = cleaned.text();
        List<DocBlock> blocks = cleaned.blocks();
        BigDecimal ratio = ClauseDiagnostics.ratio(text);
        BigDecimal conf = confidence == null ? null
                : BigDecimal.valueOf(confidence).setScale(2, RoundingMode.HALF_UP);

        List<String> notes = new ArrayList<>();
        if (!emptyPages.isEmpty()) {
            notes.add("第 " + joinPages(emptyPages) + " 页未识别出文字，可能缺段");
        }
        StructuredDocument structure = structureService.buildPreview(text, blocks, fileId);
        String structureWarning = StructureQuality.warning(structure, text);
        if (structureWarning != null) {
            notes.add(structureWarning);
        }
        if (confidence != null && confidence < ocrProps.getMinConfidence()) {
            notes.add("OCR 平均置信度偏低（" + conf + "），建议对照原图校对");
        }
        String status = notes.isEmpty() ? PolicySourceFile.STATUS_READY : PolicySourceFile.STATUS_NEEDS_REVIEW;
        String note = notes.isEmpty() ? null : truncate(String.join("；", notes), 500);

        int updated = fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, fileId)
                .eq(PolicySourceFile::getOcrState, PolicySourceFile.OCR_RUNNING)
                .isNull(PolicySourceFile::getPolicyId)
                .set(PolicySourceFile::getTextContent, text)
                .set(PolicySourceFile::getBlocksJson, codec.encode(blocks))
                .set(PolicySourceFile::getCharCount, text.length())
                .set(PolicySourceFile::getPageCount, pageCount)
                .set(PolicySourceFile::getClauseHintRatio, ratio)
                .set(PolicySourceFile::getOcrConfidence, conf)
                .set(PolicySourceFile::getParseStatus, status)
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_DONE)
                .set(PolicySourceFile::getOcrEngine, engine.name())
                .set(PolicySourceFile::getOcrPagesDone, ocrPagesTotal)
                .set(PolicySourceFile::getOcrMessage, note)
                .set(PolicySourceFile::getErrorMessage, null)
                .set(PolicySourceFile::getOcrFinishedAt, LocalDateTime.now())
                .set(PolicySourceFile::getUpdatedAt, LocalDateTime.now()));
        if (updated == 0) {
            log.info("ocr result dropped: draft confirmed or removed fileId={}", fileId);
            return;
        }
        audit("OCR_DONE", fileId, Map.of("pages", pageCount, "chars", text.length(),
                "status", status, "confidence", String.valueOf(conf)));
    }

    private void fail(Long fileId, String message) {
        String msg = truncate(message == null ? "OCR 失败" : message, 500);
        int updated = fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, fileId)
                .eq(PolicySourceFile::getOcrState, PolicySourceFile.OCR_RUNNING)
                .isNull(PolicySourceFile::getPolicyId)
                .set(PolicySourceFile::getParseStatus, PolicySourceFile.STATUS_FAILED)
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_FAILED)
                .set(PolicySourceFile::getErrorMessage, msg)
                .set(PolicySourceFile::getOcrFinishedAt, LocalDateTime.now())
                .set(PolicySourceFile::getUpdatedAt, LocalDateTime.now()));
        if (updated > 0) {
            audit("OCR_FAILED", fileId, Map.of("reason", msg));
        }
    }

    private boolean claim(Long fileId) {
        return fileMapper.update(null, new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, fileId)
                .eq(PolicySourceFile::getOcrState, PolicySourceFile.OCR_QUEUED)
                .isNull(PolicySourceFile::getPolicyId)
                .set(PolicySourceFile::getOcrState, PolicySourceFile.OCR_RUNNING)
                .set(PolicySourceFile::getOcrPagesDone, 0)
                .set(PolicySourceFile::getOcrMessage, null)
                .set(PolicySourceFile::getErrorMessage, null)
                .set(PolicySourceFile::getOcrStartedAt, LocalDateTime.now())
                .set(PolicySourceFile::getOcrFinishedAt, null)) > 0;
    }

    /** 每页调用前确认草稿仍存在且仍在识别：用户点「放弃」后要及时停，别白烧 OCR 配额 */
    private boolean cancelled(Long fileId) {
        PolicySourceFile row = fileMapper.selectById(fileId);
        return row == null || row.getPolicyId() != null
                || !PolicySourceFile.OCR_RUNNING.equals(row.getOcrState());
    }

    private void update(Long fileId, java.util.function.Consumer<LambdaUpdateWrapper<PolicySourceFile>> customizer) {
        LambdaUpdateWrapper<PolicySourceFile> wrapper = new LambdaUpdateWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getId, fileId)
                .eq(PolicySourceFile::getOcrState, PolicySourceFile.OCR_RUNNING)
                .isNull(PolicySourceFile::getPolicyId);
        customizer.accept(wrapper);
        fileMapper.update(null, wrapper);
    }

    private void audit(String action, Long fileId, Map<String, Object> payload) {
        IngestAudit sink = auditProvider.getIfAvailable();
        if (sink == null) {
            return;
        }
        try {
            sink.record(action, fileId, payload);
        } catch (Exception e) {
            log.warn("OCR 审计写入失败 action={} fileId={} reason={}", action, fileId, e.getMessage());
        }
    }

    /** 统一转 PNG：引擎只看到一种格式，GIF/BMP/TIFF 的 content-type 也就不会与内容不符 */
    private byte[] toPng(byte[] bytes) {
        try {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            if (image == null) {
                throw new OcrException("图片无法解码（仅支持 PNG/JPG/GIF/BMP/TIFF）");
            }
            long pixels = (long) image.getWidth() * image.getHeight();
            if (pixels > props.getMaxRenderPixels()) {
                throw new OcrException("图片尺寸过大（" + pixels + " 像素），请压缩后上传");
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (OcrException e) {
            throw e;
        } catch (Exception e) {
            throw new OcrException("图片转码失败：" + e.getMessage(), e);
        }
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

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
