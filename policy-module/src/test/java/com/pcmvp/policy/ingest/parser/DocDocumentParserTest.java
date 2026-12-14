package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.IngestProperties;
import com.pcmvp.policy.ingest.convert.DocConverter;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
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

    @Test
    void autoNumberingIsRenderedAsLiteralText() throws Exception {
        byte[] docx = docxWithAutoNumber();
        DocConverter converter = (source, originalName, inputExt) -> docx;
        DocDocumentParser parser = new DocDocumentParser(converter, new DocxDocumentParser(new IngestProperties()));

        ParsedDocument parsed = parser.parse(new byte[]{1, 2, 3}, "自动编号.doc", "hash");

        assertTrue(parsed.text().contains("（一）集体资产概况、权属、用途、业态要求和抵押、质押等情况；"));
        assertTrue(parsed.blocks().stream().anyMatch(b -> b.text().startsWith("（一）")));
    }

    private byte[] docxWithAutoNumber() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFNumbering numbering = doc.createNumbering();
            CTAbstractNum ctAbstract = CTAbstractNum.Factory.newInstance();
            ctAbstract.setAbstractNumId(BigInteger.ZERO);
            CTLvl lvl = ctAbstract.addNewLvl();
            lvl.setIlvl(BigInteger.ZERO);
            lvl.addNewStart().setVal(BigInteger.ONE);
            lvl.addNewNumFmt().setVal(STNumberFormat.CHINESE_COUNTING_THOUSAND);
            lvl.addNewLvlText().setVal("（%1）");
            numbering.addAbstractNum(new XWPFAbstractNum(ctAbstract));
            numbering.addNum(BigInteger.ZERO, BigInteger.ONE);

            XWPFParagraph p = doc.createParagraph();
            p.getCTP().addNewPPr().addNewNumPr().addNewNumId().setVal(BigInteger.ONE);
            p.getCTP().getPPr().getNumPr().addNewIlvl().setVal(BigInteger.ZERO);
            p.createRun().setText("集体资产概况、权属、用途、业态要求和抵押、质押等情况；");

            XWPFParagraph literal = doc.createParagraph();
            literal.createRun().setText("（二）承租人的资格条件；");

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.write(out);
            return out.toByteArray();
        }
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
