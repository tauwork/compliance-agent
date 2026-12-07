package com.pcmvp.policy.ingest;

import java.text.Normalizer;

/**
 * PDF 文本层的字符归一化。
 *
 * <p>部分 PDF（常见于网页打印件、Office 导出件）没有可靠的 ToUnicode 映射，PDFBox 会把
 * 标准汉字还原成康熙部首或 CJK 兼容字符，例如把「一条」还原成「⼀条」（U+2F00），
 * 把「十」还原成「⼗」（U+2F17）。这些字符肉眼看起来一样，但正则
 * {@code 第[一二三四五六七八九十...]条} 完全匹配不到，结构识别会退化成 PARAGRAPH。
 *
 * <p>本类只做“一对一”替换：
 * <ul>
 *   <li>康熙部首 / CJK 部首补充 / CJK 兼容汉字 → NFKC 后的标准汉字；</li>
 *   <li>U+2000–U+200A、U+3000 等 Unicode 空格 → 普通空格；</li>
 *   <li>全角数字 → 半角数字。</li>
 * </ul>
 * 替换前后字符串长度必须一致，这样 {@code DocBlock.charStart/charEnd}、clause 偏移和
 * 原页定位都不会失效。NFKC 会改变长度的字符（如带圈数字）保持原样，不冒险改偏移。
 */
public final class TextNormalizer {

    private TextNormalizer() {
    }

    /** 返回与输入等长的归一化文本；入参为 null 时返回 null。 */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        StringBuilder out = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            char mapped = mapChar(c);
            if (mapped != c) {
                if (out == null) {
                    out = new StringBuilder(text);
                }
                out.setCharAt(i, mapped);
            }
        }
        return out == null ? text : out.toString();
    }

    private static char mapChar(char c) {
        if (isUnicodeSpace(c)) {
            return ' ';
        }
        if (c >= '０' && c <= '９') {
            return (char) ('0' + (c - '０'));
        }
        if (isCompatibilityIdeograph(c)) {
            String nfkc = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFKC);
            if (nfkc.length() == 1) {
                return nfkc.charAt(0);
            }
        }
        return c;
    }

    private static boolean isUnicodeSpace(char c) {
        return c == '\u00A0' || c == '\u1680' || c == '\u202F' || c == '\u205F'
                || c == '\u3000' || (c >= '\u2000' && c <= '\u200A');
    }

    private static boolean isCompatibilityIdeograph(char c) {
        return (c >= '\u2E80' && c <= '\u2EFF')   // CJK Radicals Supplement
                || (c >= '\u2F00' && c <= '\u2FDF') // Kangxi Radicals
                || (c >= '\uF900' && c <= '\uFAFF') // CJK Compatibility Ideographs
                || (c >= '\uFE30' && c <= '\uFE4F');// CJK Compatibility Forms
    }
}
