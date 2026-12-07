package com.pcmvp.policy.ingest;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TextNormalizerTest {

    @Test
    void mapsKangxiRadicalsToStandardIdeographs() {
        String raw = "第⼀条 第⼗条 第⼆章 ⾏政⽂件";
        String normalized = TextNormalizer.normalize(raw);

        assertEquals("第一条 第十条 第二章 行政文件", normalized);
        assertEquals(raw.length(), normalized.length(), "归一化必须保持长度，块偏移才不失效");
    }

    @Test
    void mapsUnicodeSpacesToAsciiSpace() {
        assertEquals("  第一条", TextNormalizer.normalize("\u2003\u2003第一条"));
        assertEquals("  第一条", TextNormalizer.normalize("\u3000\u3000第一条"));
        assertEquals("a b", TextNormalizer.normalize("a\u00A0b"));
    }

    @Test
    void mapsFullWidthDigits() {
        assertEquals("2024 21", TextNormalizer.normalize("２０２４ ２１"));
    }

    @Test
    void leavesRegularChinesePunctuationUntouched() {
        String text = "第一条 内容。\n第二条 内容；";
        assertEquals(text, TextNormalizer.normalize(text));
    }

    @Test
    void diagnosticsCountRadicalArticleHeadings() {
        String text = "\u2003\u2003第⼀条 内容一。\n\u2003\u2003第⼗条 内容十。";
        assertEquals(2, ClauseDiagnostics.articleHeadingCount(text));
        assertEquals("1.00", ClauseDiagnostics.ratio(text).toPlainString());
    }
}
