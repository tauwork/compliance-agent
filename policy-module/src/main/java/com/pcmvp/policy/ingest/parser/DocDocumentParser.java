package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.convert.DocConverter;
import com.pcmvp.policy.ingest.model.DocMeta;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import org.springframework.stereotype.Component;

/**
 * 老式 Word 97-2003（.doc）与 RTF：先由 LibreOffice 转成 docx，再复用 {@link DocxDocumentParser}。
 * <p>这样结构抽取、标题/表格/页眉页脚处理只有一套代码；转换是唯一的外部依赖。
 * 纯文本 .doc 也能走这里，代价是每次上传多一次进程启动（默认 1~5 秒）。
 */
@Component
public class DocDocumentParser implements DocumentParser {

    private final DocConverter converter;
    private final DocxDocumentParser docxParser;

    public DocDocumentParser(DocConverter converter, DocxDocumentParser docxParser) {
        this.converter = converter;
        this.docxParser = docxParser;
    }

    @Override
    public String parserVersion() {
        // doc-lo-2：随 docx-2 升级（新增 Word 自动编号还原）
        return "doc-lo-2";
    }

    @Override
    public boolean supports(FileKind kind) {
        return kind == FileKind.DOC || kind == FileKind.RTF;
    }

    @Override
    public String sourceType(FileKind kind) {
        return kind == FileKind.RTF ? "rtf" : "doc";
    }

    @Override
    public ParsedDocument parse(byte[] bytes, String filename, String fileHash) {
        boolean rtf = isRtf(bytes);
        byte[] docx = converter.toDocx(bytes, filename, rtf ? "rtf" : "doc");
        ParsedDocument parsed;
        try {
            parsed = docxParser.parse(docx, baseName(filename) + ".docx", fileHash);
        } catch (DocumentParseException e) {
            throw new DocumentParseException("旧版 Word 解析失败：" + e.getMessage(), e);
        }

        DocMeta old = parsed.meta();
        String note = "旧版 Word 已由 LibreOffice 转换为 .docx 后解析，复杂排版请校对";
        if (old.note() != null && !old.note().isBlank()) {
            note = old.note() + "；" + note;
        }
        DocMeta meta = DocMeta.of(rtf ? "rtf" : "doc", fileHash, "Word 97-2003 → OOXML",
                old.pageCount(), old.charCount(), old.scannedPages(), old.headerFooter(),
                old.encodingUncertain(), note);
        return new ParsedDocument(parsed.text(), parsed.blocks(), meta);
    }

    /** 有些 WPS/网页导出的 .doc 实际是 RTF；按内容而不是后缀选输入扩展名 */
    private boolean isRtf(byte[] bytes) {
        if (bytes == null || bytes.length < 5) {
            return false;
        }
        return bytes[0] == '{' && bytes[1] == '\\' && bytes[2] == 'r' && bytes[3] == 't' && bytes[4] == 'f';
    }

    private String baseName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "legacy-word";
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
        return name.isEmpty() ? "legacy-word" : name;
    }
}
