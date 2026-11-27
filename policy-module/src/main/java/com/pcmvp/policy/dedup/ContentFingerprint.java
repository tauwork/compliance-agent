package com.pcmvp.policy.dedup;

import java.text.Normalizer;

/**
 * 正文指纹：只用于“判断两份正文是否同一份”，不改变入库原文。
 * <p>归一化目标：让换行、空白、全半角、常见标点变体不再影响比对；
 * 但不删除有语义的标点，避免 {@code 3.5%} 与 {@code 35%} 这类内容被误判为同一段。
 */
public final class ContentFingerprint {

    private ContentFingerprint() {
    }

    /** 归一化正文：NFKC + 去空白/零宽 + 统一引号、破折号与中文标点。 */
    public static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); ) {
            int cp = n.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || cp == 0x00A0 || cp == 0x3000
                    || (cp >= 0x200B && cp <= 0x200D) || cp == 0xFEFF) {
                continue;
            }
            switch (cp) {
                case '“', '”', '„', '‟', '「', '」' -> sb.append('"');
                case '‘', '’', '‚', '‛', '『', '』' -> sb.append('\'');
                case '—', '–', '―' -> sb.append('-');
                case '…' -> sb.append("...");
                case '，', '、' -> sb.append(',');
                case '。' -> sb.append('.');
                case '；' -> sb.append(';');
                case '：' -> sb.append(':');
                case '！' -> sb.append('!');
                case '？' -> sb.append('?');
                case '【', '〔' -> sb.append('[');
                case '】', '〕' -> sb.append(']');
                case '《', '〈' -> sb.append('<');
                case '》', '〉' -> sb.append('>');
                default -> sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    /** SHA-256 十六进制；空归一化结果返回 null。 */
    public static String sha256(String normalized) {
        return com.pcmvp.policy.structure.Hashes.sha256(normalized);
    }

    /**
     * 64 位 SimHash：按 4 字符 shingle 加权，长度不足 4 时退化为整串。
     * <p>用于近似重复：改一个错别字、加页眉不会让 64 位全部翻转，仍能被识别为高度相似。
     */
    public static long simhash(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return 0L;
        }
        int[] weights = new int[64];
        int n = 4;
        if (normalized.length() < n) {
            addShingle(weights, normalized);
        } else {
            for (int i = 0; i + n <= normalized.length(); i++) {
                addShingle(weights, normalized.substring(i, i + n));
            }
        }
        long out = 0L;
        for (int b = 0; b < 64; b++) {
            if (weights[b] > 0) {
                out |= 1L << b;
            }
        }
        return out;
    }

    /** 0.0 ~ 1.0：1 表示 64 位完全一致。 */
    public static double similarity(long a, long b) {
        return 1.0 - (double) Long.bitCount(a ^ b) / 64.0;
    }

    private static void addShingle(int[] weights, String shingle) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < shingle.length(); i++) {
            hash ^= shingle.charAt(i);
            hash *= 0x100000001b3L;
        }
        for (int b = 0; b < 64; b++) {
            weights[b] += ((hash >>> b) & 1L) == 1L ? 1 : -1;
        }
    }
}
