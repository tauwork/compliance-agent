package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.convert.DocConverter;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocDocumentParserTest {

    @Test
    void legacyDocIsConvertedThenParsedAndSourceTypeIsDoc() throws Exception {
        byte[] docx = docxWith("第一段正文");
        DocConverter converter = (source, originalName, inputExt) -> docx;
        DocDocumentParser parser = new DocDocumentParser(converter, new DocxDocumentParser(new IngestProperties()));

        ParsedDocument parsed = parser.parse(new byte[]{1, 2, 3}, "材料.doc", "hash");

        assertEquals("doc", parsed.meta().sourceType());
        assertTrue(parsed.text().contains("第一段正文"));
        assertTrue(parsed.meta().note().contains("LibreOffice"));
    }

    @Test
    void rtfRenamedToDocKeepsRtfSourceType() throws Exception {
        byte[] docx = docxWith("RTF 正文");
        DocConverter converter = (source, originalName, inputExt) -> docx;
        DocDocumentParser parser = new DocDocumentParser(converter, new DocxDocumentParser(new IngestProperties()));

        ParsedDocument parsed = parser.parse(
                "{\\rtf1\\ansi RTF 正文}".getBytes(StandardCharsets.US_ASCII),
                "伪装.doc", "hash");

        assertEquals("rtf", parsed.meta().sourceType());
        assertTrue(parsed.text().contains("RTF 正文"));
    }

    private byte[] docxWith(String text) throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText(text);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.write(out);
            return out.toByteArray();
        }
    }
}
