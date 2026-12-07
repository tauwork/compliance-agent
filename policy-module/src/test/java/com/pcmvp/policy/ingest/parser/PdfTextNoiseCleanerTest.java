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

    @Test
    void removesRepeatedRunningHeadersAndUrlFooters() {
        List<DocBlock> blocks = List.of(
                page("2024/2/4 09:31 某处置办法\n第一条 第一页正文。\n"
                        + "szfb.sz.gov.cn/gkmlpt/content/11/11073/post_1.html 1/3", 1),
                pageBreak(2),
                page("2024/2/4 09:31 某处置办法\n第二条 第二页正文。\n"
                        + "szfb.sz.gov.cn/gkmlpt/content/11/11073/post_1.html 2/3", 2),
                pageBreak(3),
                page("2024/2/4 09:31 某处置办法\n第三条 第三页正文。\n"
                        + "szfb.sz.gov.cn/gkmlpt/content/11/11073/post_1.html 3/3", 3)
        );

        PdfTextNoiseCleaner.Cleaned cleaned = PdfTextNoiseCleaner.clean("", blocks);
        String text = cleaned.text();

        assertFalse(text.contains("2024/2/4"), "跨页重复页眉应被删除");
        assertFalse(text.contains("szfb.sz.gov.cn"), "URL + 页码页脚应被删除");
        assertTrue(text.contains("第一条 第一页正文。"));
        assertTrue(text.contains("第二条 第二页正文。"));
        assertTrue(text.contains("第三条 第三页正文。"));

        for (DocBlock block : cleaned.blocks()) {
            assertEquals(block.text(), text.substring(block.charStart(), block.charEnd()));
        }
    }

    @Test
    void dropsWebsiteFooterTailButKeepsPolicyBody() {
        List<DocBlock> blocks = List.of(
                page("第一条 正文内容。\n第六十五条 本办法自印发之日起施行。\n"
                        + "相关政策法规 / 解读:\n《某办法》政策解读\n"
                        + "网站标识码：4403000000\n公安备案号：44030000000000号", 1)
        );

        PdfTextNoiseCleaner.Cleaned cleaned = PdfTextNoiseCleaner.clean("", blocks);
        String text = cleaned.text();

        assertTrue(text.contains("第六十五条 本办法自印发之日起施行。"));
        assertFalse(text.contains("相关政策法规"));
        assertFalse(text.contains("网站标识码"));
        assertFalse(text.contains("公安备案号"));
    }

    @Test
    void dropsGovernmentDocumentTail() {
        List<DocBlock> blocks = List.of(
                page("第三十八条 本办法自印发之日起施行。\n"
                        + "信息公开选项：依申请公开\n"
                        + "抄送：各区财政局。\n"
                        + "深圳市财政局办公室 2024 年 7 月 10 日印发", 1)
        );

        PdfTextNoiseCleaner.Cleaned cleaned = PdfTextNoiseCleaner.clean("", blocks);
        String text = cleaned.text();

        assertTrue(text.contains("第三十八条 本办法自印发之日起施行。"));
        assertFalse(text.contains("信息公开选项"));
        assertFalse(text.contains("抄送"));
        assertFalse(text.contains("2024 年 7 月 10 日印发"));
    }

    @Test
    void doesNotGlueArticleHeadingAcrossPageBoundary() {
        List<DocBlock> blocks = List.of(
                page("第一条 上一页正文。\n/ 1 /", 1),
                pageBreak(2),
                page("第二条 下一页开头的新条款。", 2)
        );

        String text = PdfTextNoiseCleaner.clean("", blocks).text();

        assertTrue(text.contains("\n第二条 下一页开头的新条款。"),
                "页边界落在条号前时应保留换行，不能把第二条粘到第一条末尾");
        assertFalse(text.contains("第一条 上一页正文。第二条"));
    }

    private static DocBlock page(String text, int page) {
        return new DocBlock(text, DocBlock.KIND_PAGE, page, null, null, null, 0, 0);
    }

    private static DocBlock pageBreak(int page) {
        return new DocBlock("", DocBlock.KIND_PAGE_BREAK, page, null, null, null, 0, 0);
    }
}
