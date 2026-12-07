package com.pcmvp.policy.structure;

import com.pcmvp.policy.ingest.BlockCodec;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.structure.model.ChunkUnit;
import com.pcmvp.policy.structure.model.ClauseUnit;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结构扫描器纯解析测试（不连库、不起 Spring）。
 * <p>覆盖方案 7.1 的 11 个用例；额外断言 clause/chunk 的 charStart/charEnd 能回查原文，
 * 这是“引用可回溯”的底线，偏移错了页码与高亮都会错。
 */
class StructureScannerTest {

    private static final int MAX = 6000;

    private static StructureScanner.ScanResult scan(String text) {
        return scan(text, MAX);
    }

    private static StructureScanner.ScanResult scan(String text, int max) {
        return new StructureScanner(text, PlainTextBlockBuilder.build(text), max, 1L, new BlockCodec()).scan();
    }

    @Test
    void arabicArticleNumbers() {
        String text = "第1条 内容一。\n第2条 内容二。\n第3条 内容三。\n第4条 内容四。\n第5条 内容五。";
        StructureScanner.ScanResult r = scan(text);

        assertEquals("ARTICLE", r.mode());
        assertEquals(5, r.clauses().size());
        List<String> nos = r.clauses().stream().map(ClauseUnit::clauseNo).toList();
        assertEquals(List.of("第1条", "第2条", "第3条", "第4条", "第5条"), nos);
        assertEquals("内容一。", r.clauses().get(0).content());
        assertSubstrings(text, r);
    }

    @Test
    void chineseArticleNumbers() {
        String text = "第一条 内容一。\n第二条 内容二。\n第三条 内容三。\n第四条 内容四。\n第五条 内容五。";
        StructureScanner.ScanResult r = scan(text);

        assertEquals("ARTICLE", r.mode());
        assertEquals(5, r.clauses().size());
        assertEquals(List.of("第一条", "第二条", "第三条", "第四条", "第五条"),
                r.clauses().stream().map(ClauseUnit::clauseNo).toList());
        assertSubstrings(text, r);
    }

    @Test
    void kangxiRadicalsAndUnicodeSpacesAreRecognized() {
        // 模拟网页打印 PDF：行首是 U+2003，条号里的「一/二/十」是康熙部首。
        String text = "\u2003\u2003第⼀条 内容一。\n"
                + "\u2003\u2003第⼆条 内容二。\n"
                + "\u2003\u2003第⼗条 内容十。";
        StructureScanner.ScanResult r = scan(text);

        assertEquals("ARTICLE", r.mode());
        assertEquals(3, r.clauses().size());
        assertEquals(List.of("第一条", "第二条", "第十条"),
                r.clauses().stream().map(ClauseUnit::clauseNo).toList());
        assertEquals("内容一。", r.clauses().get(0).content());
        assertEquals("内容十。", r.clauses().get(2).content());
    }

    @Test
    void spacesInsideArticleNumber() {
        String spaced = "第 1 条 内容一。\n第 2 条 内容二。\n第 3 条 内容三。";
        String plain = "第1条 内容一。\n第2条 内容二。\n第3条 内容三。";
        StructureScanner.ScanResult a = scan(spaced);
        StructureScanner.ScanResult b = scan(plain);

        assertEquals(3, a.clauses().size());
        assertEquals(b.clauses().stream().map(ClauseUnit::clauseKey).toList(),
                a.clauses().stream().map(ClauseUnit::clauseKey).toList());
        assertEquals("内容一。", a.clauses().get(0).content());
        assertSubstrings(spaced, a);
    }

    @Test
    void chapterDoesNotStickToPreviousClause() {
        String text = "第一章 总则\n第一条 总则内容。\n第二章 决策\n第二条 决策内容。";
        StructureScanner.ScanResult r = scan(text);

        assertEquals(2, r.clauses().size());
        ClauseUnit first = r.clauses().get(0);
        ClauseUnit second = r.clauses().get(1);
        assertEquals("总则内容。", first.content());
        assertFalse(first.content().contains("第二章"));
        assertEquals("第一章 总则", first.path());
        assertEquals("第二章 决策", second.path());

        List<ChunkUnit> chapters = r.chunks().stream()
                .filter(c -> "chapter".equals(c.unitType())).toList();
        assertEquals(2, chapters.size());
        assertTrue(chapters.stream().noneMatch(ChunkUnit::citable));
        assertSubstrings(text, r);
    }

    @Test
    void longClauseSplitsIntoParts() {
        String body = "甲".repeat(7000);
        String text = "第一条 " + body + "\n第二条 短内容。";
        StructureScanner.ScanResult r = scan(text, 3000);

        assertEquals(2, r.clauses().size());
        String clauseKey = r.clauses().get(0).clauseKey();
        List<ChunkUnit> parts = r.chunks().stream()
                .filter(c -> "clause".equals(c.unitType()))
                .filter(c -> clauseKey.equals(c.clauseKey()))
                .toList();
        assertEquals(3, parts.size());
        for (int i = 0; i < parts.size(); i++) {
            assertEquals(i + 1, parts.get(i).partNo());
            assertNotNull(parts.get(i).clauseKey());
        }
        assertEquals(7000, parts.stream().mapToInt(ChunkUnit::charCount).sum());
        assertSubstrings(text, r);
    }

    @Test
    void tableStaysOutOfClauseContent() {
        String text = "第一条 条款正文。\n项目|金额\n第二条 后文。";
        List<DocBlock> blocks = List.of(
                new DocBlock("第一条 条款正文。", DocBlock.KIND_LINE, 1, 1, null, null, 0, 9),
                new DocBlock("项目|金额", DocBlock.KIND_TABLE, 1, 2, null, null, 10, 15),
                new DocBlock("第二条 后文。", DocBlock.KIND_LINE, 1, 3, null, null, 16, 23));
        StructureScanner.ScanResult r =
                new StructureScanner(text, blocks, MAX, 1L, new BlockCodec()).scan();

        assertEquals(2, r.clauses().size());
        assertFalse(r.clauses().get(0).content().contains("项目"));

        List<ChunkUnit> tables = r.chunks().stream()
                .filter(c -> "table".equals(c.unitType())).toList();
        assertEquals(1, tables.size());
        assertEquals("项目|金额", tables.get(0).content());
        assertEquals(r.clauses().get(0).clauseKey(), tables.get(0).clauseKey());
        assertTrue(tables.get(0).citable());
        assertSubstrings(text, r);
    }

    @Test
    void itemModeUsesTopLevelNumbersAsClauses() {
        String text = "一、总则\n（一）适用范围\n（二）解释口径\n"
                + "二、决策\n（一）决策程序\n（二）决策记录\n"
                + "三、监督\n（一）日常检查\n（二）整改要求";
        StructureScanner.ScanResult r = scan(text);

        assertEquals("ITEM", r.mode());
        assertEquals(3, r.clauses().size());
        assertTrue(r.clauses().get(0).content().contains("（一）适用范围"));
        assertSubstrings(text, r);
    }

    @Test
    void tocLinesAreSkipped() {
        String text = "第一条 总则............1\n第二条 决策............2\n第三条 监督............3\n"
                + "第四条 责任............4\n第五条 附则............5\n第六条 其他............6\n"
                + "第七条 说明............7\n第八条 生效............8\n第九条 解释............9\n"
                + "第十条 终止............10\n\n第一条 实际正文内容。";
        StructureScanner.ScanResult r = scan(text);

        assertEquals(1, r.clauses().size());
        assertEquals("实际正文内容。", r.clauses().get(0).content());
        assertSubstrings(text, r);
    }

    @Test
    void appendixClausesGetAppendixPath() {
        String text = "第一条 正文内容。\n附件1\n第一条 附件里的内容。";
        StructureScanner.ScanResult r = scan(text);

        assertEquals(2, r.clauses().size());
        assertEquals("附件1", r.clauses().get(1).path());
        assertFalse(r.clauses().get(0).clauseKey().equals(r.clauses().get(1).clauseKey()));
        assertSubstrings(text, r);
    }

    @Test
    void duplicateClauseNumbersGetOccurrenceSuffix() {
        String text = "第五条 第一个五条。\n第五条 第二个五条。";
        StructureScanner.ScanResult r = scan(text);

        assertEquals(2, r.clauses().size());
        List<String> keys = r.clauses().stream().map(ClauseUnit::clauseKey).toList();
        assertEquals(List.of("1:第5条:1", "1:第5条:2"), keys);
    }

    @Test
    void chineseAndArabicNumbersShareNormalizedKey() {
        // 历史种子 clause_no 是“第8条”，原文是“第八条”，归一化后必须能对上，否则回填会把旧条款整批作废
        StructureScanner.ScanResult cn = scan("第八条 内容。");
        StructureScanner.ScanResult ar = scan("第8条 内容。");

        assertEquals("1:第8条:1", cn.clauses().get(0).clauseKey());
        assertEquals(ar.clauses().get(0).clauseKey(), cn.clauses().get(0).clauseKey());
        assertEquals(13, StructureScanner.chineseToArabic("十三"));
        assertEquals(20, StructureScanner.chineseToArabic("二十"));
        assertEquals(123, StructureScanner.chineseToArabic("一百二十三"));
    }

    @Test
    void emptyOrTitleOnlyDocumentDoesNotThrow() {
        StructureScanner.ScanResult empty = scan("");
        assertEquals(0, empty.clauses().size());
        assertFalse(empty.warnings().isEmpty());

        StructureScanner.ScanResult titleOnly = scan("关于印发某某管理办法的通知");
        assertEquals(0, titleOnly.clauses().size());
        assertTrue(titleOnly.warnings().stream().anyMatch(w -> w.contains("no clause recognized")));
    }

    /** 每段内容都必须能用 charStart/charEnd 从原文精确切出来。 */
    private static void assertSubstrings(String text, StructureScanner.ScanResult r) {
        for (ClauseUnit c : r.clauses()) {
            assertTrue(c.charStart() >= 0 && c.charEnd() <= text.length(),
                    "clause offset out of range: " + c.clauseKey());
            assertEquals(c.content(), text.substring(c.charStart(), c.charEnd()),
                    "clause content mismatch: " + c.clauseKey());
        }
        for (ChunkUnit u : r.chunks()) {
            assertTrue(u.charStart() >= 0 && u.charEnd() <= text.length(),
                    "chunk offset out of range: " + u.chunkKey());
            assertEquals(u.content(), text.substring(u.charStart(), u.charEnd()),
                    "chunk content mismatch: " + u.chunkKey());
        }
        List<String> keys = new ArrayList<>(r.chunks().stream()
                .map(ChunkUnit::chunkKey).collect(Collectors.toList()));
        assertEquals(keys.size(), keys.stream().distinct().count(), "duplicate chunkKey: " + keys);
    }
}
