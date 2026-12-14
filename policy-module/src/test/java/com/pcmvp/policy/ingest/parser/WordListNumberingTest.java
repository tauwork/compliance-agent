package com.pcmvp.policy.ingest.parser;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.junit.jupiter.api.Test;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class WordListNumberingTest {

    @Test
    void chineseCountingRendersParenthesizedPrefixInSequence() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            attachOneLevel(doc, STNumberFormat.CHINESE_COUNTING_THOUSAND, "（%1）");
            WordListNumbering numbering = WordListNumbering.of(doc);

            assertEquals("（一）", numbering.prefix(numbered(doc, "集体资产概况、权属、用途、业态要求和抵押、质押等情况；")));
            assertEquals("（二）", numbering.prefix(numbered(doc, "承租人的资格条件；")));
            assertEquals("（三）", numbering.prefix(numbered(doc, "交易条件；")));
        }
    }

    @Test
    void decimalTemplateRendersArabicPrefix() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            attachOneLevel(doc, STNumberFormat.DECIMAL, "%1.");
            WordListNumbering numbering = WordListNumbering.of(doc);

            assertEquals("1.", numbering.prefix(numbered(doc, "第一项")));
            assertEquals("2.", numbering.prefix(numbered(doc, "第二项")));
        }
    }

    @Test
    void bulletProducesNoPrefix() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            attachOneLevel(doc, STNumberFormat.BULLET, "•");
            assertNull(WordListNumbering.of(doc).prefix(numbered(doc, "要点")));
        }
    }

    @Test
    void noneFormatProducesNoPrefix() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            attachOneLevel(doc, STNumberFormat.NONE, "%1");
            assertNull(WordListNumbering.of(doc).prefix(numbered(doc, "要点")));
        }
    }

    @Test
    void paragraphWithoutNumberingAndDocWithoutNumberingTableAreSafe() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            WordListNumbering numbering = WordListNumbering.of(doc);

            XWPFParagraph plain = doc.createParagraph();
            plain.createRun().setText("普通段落");
            assertNull(numbering.prefix(plain));
        }
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph p = doc.createParagraph();
            p.createRun().setText("没有编号表的段落");
            assertNull(WordListNumbering.of(doc).prefix(p));
        }
    }

    @Test
    void higherLevelUsesParentCounterAndNextTopLevelRestartsSub() throws Exception {
        try (XWPFDocument doc = new XWPFDocument()) {
            attachTwoLevels(doc, STNumberFormat.DECIMAL, "%1", STNumberFormat.DECIMAL, "%1.%2");
            WordListNumbering numbering = WordListNumbering.of(doc);

            assertEquals("1", numbering.prefix(numbered(doc, "一")));
            assertEquals("2", numbering.prefix(numbered(doc, "二")));
            assertEquals("2.1", numbering.prefix(numbered(doc, "子项", 1)));
            assertEquals("2.2", numbering.prefix(numbered(doc, "子项2", 1)));
            assertEquals("3", numbering.prefix(numbered(doc, "三")));
        }
    }

    @Test
    void formatterHelpersCoverCommonWordFormats() {
        assertEquals("一", WordListNumbering.chinese(1, false));
        assertEquals("十", WordListNumbering.chinese(10, false));
        assertEquals("十一", WordListNumbering.chinese(11, false));
        assertEquals("二十", WordListNumbering.chinese(20, false));
        assertEquals("一百一十", WordListNumbering.chinese(110, false));
        assertEquals("一百零一", WordListNumbering.chinese(101, false));
        assertEquals("拾", WordListNumbering.chinese(10, true));
        assertEquals("10000", WordListNumbering.chinese(10000, false));
        assertEquals("a", WordListNumbering.letters(1, false));
        assertEquals("z", WordListNumbering.letters(26, false));
        assertEquals("aa", WordListNumbering.letters(27, false));
        assertEquals("A", WordListNumbering.letters(1, true));
        assertEquals("i", WordListNumbering.roman(1, false));
        assertEquals("IX", WordListNumbering.roman(9, true));
        assertEquals("1", WordListNumbering.format(1, "unknownFmt"));
    }

    private XWPFParagraph numbered(XWPFDocument doc, String text) {
        return numbered(doc, text, 0);
    }

    private XWPFParagraph numbered(XWPFDocument doc, String text, int ilvl) {
        XWPFParagraph p = doc.createParagraph();
        p.getCTP().addNewPPr().addNewNumPr().addNewNumId().setVal(BigInteger.ONE);
        p.getCTP().getPPr().getNumPr().addNewIlvl().setVal(BigInteger.valueOf(ilvl));
        p.createRun().setText(text);
        return p;
    }

    private void attachOneLevel(XWPFDocument doc, STNumberFormat.Enum fmt, String lvlText) {
        attachLevels(doc, new String[]{lvlText}, new STNumberFormat.Enum[]{fmt});
    }

    private void attachTwoLevels(XWPFDocument doc, STNumberFormat.Enum fmt1, String lvlText1,
                                 STNumberFormat.Enum fmt2, String lvlText2) {
        attachLevels(doc, new String[]{lvlText1, lvlText2}, new STNumberFormat.Enum[]{fmt1, fmt2});
    }

    private void attachLevels(XWPFDocument doc, String[] lvlTexts, STNumberFormat.Enum[] fmts) {
        XWPFNumbering numbering = doc.createNumbering();
        CTAbstractNum ctAbstract = CTAbstractNum.Factory.newInstance();
        ctAbstract.setAbstractNumId(BigInteger.ZERO);
        for (int i = 0; i < lvlTexts.length; i++) {
            CTLvl lvl = ctAbstract.addNewLvl();
            lvl.setIlvl(BigInteger.valueOf(i));
            lvl.addNewStart().setVal(BigInteger.ONE);
            lvl.addNewNumFmt().setVal(fmts[i]);
            lvl.addNewLvlText().setVal(lvlTexts[i]);
        }
        numbering.addAbstractNum(new XWPFAbstractNum(ctAbstract));
        numbering.addNum(BigInteger.ZERO, BigInteger.ONE);
    }
}
