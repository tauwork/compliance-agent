package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.model.BlockCollector;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.DocMeta;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * docx：按 body 顺序遍历段落与表格，避免"先抽全部段落再抽表格"造成的错序。
 * <p>页眉页脚不丢：红头文件的密级、版记常在这里，抽出来放 meta 留档，但不进正文。
 * 老式二进制 .doc 与加密 docx 同属 OLE2，判型阶段已拒绝。
 */
@Component
public class DocxDocumentParser implements DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(DocxDocumentParser.class);

    private final IngestProperties props;

    public DocxDocumentParser(IngestProperties props) {
        this.props = props;
    }

    @Override
    public String parserVersion() {
        // docx-2：新增 Word 自动编号还原（WordListNumbering），编号段落文本可能变化
        return "docx-2";
    }

    @Override
    public boolean supports(FileKind kind) {
        return kind == FileKind.DOCX;
    }

    @Override
    public String sourceType(FileKind kind) {
        return "docx";
    }

    @Override
    public ParsedDocument parse(byte[] bytes, String filename, String fileHash) {
        BlockCollector collector = new BlockCollector(props.getMaxChars());
        String headerFooter;
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            WordListNumbering numbering = WordListNumbering.of(doc);
            int seq = 0;
            for (IBodyElement el : doc.getBodyElements()) {
                seq++;
                if (el instanceof XWPFParagraph p) {
                    String styleId = p.getStyle();
                    boolean heading = isHeading(doc, styleId, p);
                    String raw = p.getText();
                    String prefix = numbering.prefix(p);
                    String text = (prefix == null ? "" : prefix) + (raw == null ? "" : raw);
                    collector.add(text, heading ? DocBlock.KIND_HEADING : DocBlock.KIND_PARAGRAPH,
                            null, seq, styleId, null);
                } else if (el instanceof XWPFTable t) {
                    for (XWPFTableRow row : t.getRows()) {
                        List<String> cells = new ArrayList<>();
                        for (XWPFTableCell cell : row.getTableCells()) {
                            String v = cell.getText();
                            cells.add(v == null ? "" : v.trim());
                        }
                        collector.add(String.join(" | ", cells), DocBlock.KIND_TABLE, null, seq, null, null);
                    }
                }
            }
            headerFooter = collectHeaderFooter(doc);
        } catch (Exception e) {
            throw new DocumentParseException("docx 解析失败：" + rootMessage(e), e);
        }
        if (collector.isEmpty()) {
            throw new DocumentParseException("docx 里没有可解析的文字（可能整篇是图片，需 OCR，下一阶段支持）");
        }
        DocMeta meta = DocMeta.of("docx", fileHash, "OOXML", null, collector.length(), List.of(),
                headerFooter, false, "");
        return collector.build(meta);
    }

    private boolean isHeading(XWPFDocument doc, String styleId, XWPFParagraph p) {
        if (styleId == null || styleId.isBlank()) {
            return false;
        }
        if (styleId.matches("(?i)heading\\s*[1-6]") || styleId.matches("^[1-6]$")) {
            return true;
        }
        try {
            var style = doc.getStyles() == null ? null : doc.getStyles().getStyle(styleId);
            if (style != null && style.getName() != null) {
                return style.getName().contains("标题") || style.getName().toLowerCase().contains("heading");
            }
        } catch (Exception e) {
            // 样式表缺失时 getStyle 会抛，不影响正文抽取，留一行 debug 便于排查
            log.debug("docx 样式解析失败 styleId={} reason={}", styleId, e.getMessage());
        }
        return false;
    }

    private String collectHeaderFooter(XWPFDocument doc) {
        List<String> parts = new ArrayList<>();
        try {
            doc.getHeaderList().forEach(h -> h.getParagraphs().forEach(p -> addIfText(parts, p.getText())));
            doc.getFooterList().forEach(f -> f.getParagraphs().forEach(p -> addIfText(parts, p.getText())));
        } catch (Exception e) {
            log.debug("docx 页眉页脚抽取失败 reason={}", e.getMessage());
        }
        return String.join(" / ", parts);
    }

    private void addIfText(List<String> parts, String text) {
        if (text != null && !text.isBlank() && parts.size() < 20) {
            parts.add(text.trim());
        }
    }

    private String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String msg = cur.getMessage();
        return msg == null || msg.isBlank() ? cur.getClass().getSimpleName() : msg;
    }
}
