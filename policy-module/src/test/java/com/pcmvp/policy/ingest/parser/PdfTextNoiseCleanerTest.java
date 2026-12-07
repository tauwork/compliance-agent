package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.model.DocBlock;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfTextNoiseCleanerTest {

    @Test
    void removesPageFootersAndRestoresWordSplitAcrossPages() {
        List<DocBlock> blocks = List.of(
                page("第一条 正文。\n\n第二段。\n/ 1 /\n", 1),
                pageBreak(2),
                page("（此页无正文）\n某某局\n2024 年 1 月 1 日\n（联系人：张三，电话：123）\n/ 2 /\n", 2),
                pageBreak(3),
                page("底价通过评\n/ 3 /\n\n\n估方式确定。\n\n第三条 末段。\n", 3)
        );

        PdfTextNoiseCleaner.Cleaned cleaned = PdfTextNoiseCleaner.clean("", blocks);
        String text = cleaned.text();

        assertFalse(text.contains("/ 1 /"), "页码脚注应被删除");
        assertFalse(text.contains("/ 2 /"), "页码脚注应被删除");
        assertFalse(text.contains("/ 3 /"), "页码脚注应被删除");
        assertFalse(text.contains("此页无正文"), "占位行应被删除");
        assertFalse(text.contains("联系人"), "联系人行应被删除");
        assertTrue(text.contains("通过评估方式"), "跨页断开的词语应复原");
        assertTrue(text.contains("第一条 正文。\n\n第二段。"), "正文段落之间的空行应保留");

        for (DocBlock block : cleaned.blocks()) {
            assertEquals(block.text(), text.substring(block.charStart(), block.charEnd()),
                    "块的字符区间必须与清洗后全文一致");
        }
    }

    private static DocBlock page(String text, int page) {
        return new DocBlock(text, DocBlock.KIND_PAGE, page, null, null, null, 0, 0);
    }

    private static DocBlock pageBreak(int page) {
        return new DocBlock("", DocBlock.KIND_PAGE_BREAK, page, null, null, null, 0, 0);
    }
}
