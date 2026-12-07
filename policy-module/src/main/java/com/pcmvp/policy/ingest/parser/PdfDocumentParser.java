package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.model.BlockCollector;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.DocMeta;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import org.springframework.stereotype.Component;

/**
 * PDF 文本层解析：逐页抽取，扫描页交给 OCR 队列，而不是在这里抛异常。
 * <p>为什么不再直接拒绝扫描件：P1 起 OCR 是异步链路，"有没有文本层"只有把文件打开才知道，
 * 因此解析器只负责如实报告（pages / scannedPages），由摄取服务决定"直接入库、入 OCR 队列、还是拒绝"。
 */
@Component
public class PdfDocumentParser implements DocumentParser {

    private final IngestProperties props;
    private final PdfPageScanner scanner;

    public PdfDocumentParser(IngestProperties props, PdfPageScanner scanner) {
        this.props = props;
        this.scanner = scanner;
    }

    @Override
    public String parserVersion() {
        return "pdf-1";
    }

    @Override
    public boolean supports(FileKind kind) {
        return kind == FileKind.PDF;
    }

    @Override
    public String sourceType(FileKind kind) {
        return "pdf";
    }

    @Override
    public ParsedDocument parse(byte[] bytes, String filename, String fileHash) {
        PdfPageScanner.Scan scan = scanner.scan(bytes);
        BlockCollector collector = new BlockCollector(props.getMaxChars());
        for (PdfPageScanner.PageText page : scan.pages()) {
            if (!collector.isEmpty()) {
                // 页间留一个空块 → 全文里出现空行，保住 split() 的段落回退
                collector.add("", DocBlock.KIND_PAGE_BREAK, page.pageNo(), null, null, null);
            }
            collector.add(page.text(), DocBlock.KIND_PAGE, page.pageNo(), null, null, null);
        }
        // 全页无文本层时 collector 为空，text() 为 ""，由摄取服务触发 OCR 或明确拒绝
        String note = "";
        if (scan.replacement() > Math.max(50, collector.length() / 100)) {
            note = "文本层疑似乱码（字体缺 ToUnicode 映射），请校对后再确认";
        }
        DocMeta meta = DocMeta.of("pdf", fileHash, null, scan.pageCount(), collector.length(),
                scan.scannedPages(), null, false, note);
        // 页脚噪声在这里清掉：后续 OCR 回写、确认入库、结构预览拿到的都是干净正文
        ParsedDocument raw = collector.build(meta);
        PdfTextNoiseCleaner.Cleaned cleaned = PdfTextNoiseCleaner.clean(raw.text(), raw.blocks());
        DocMeta cleanMeta = DocMeta.of(meta.sourceType(), meta.fileHash(), meta.encoding(),
                meta.pageCount(), cleaned.text().length(), meta.scannedPages(), meta.headerFooter(),
                meta.encodingUncertain(), meta.note());
        return new ParsedDocument(cleaned.text(), cleaned.blocks(), cleanMeta);
    }
}
