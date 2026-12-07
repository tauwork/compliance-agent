package com.pcmvp.policy.ingest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 条款号质量诊断。
 * <p>摄取层与 OCR 完成后的质量判定必须用同一套口径，否则会出现"上传时提示命中率低、
 * OCR 完成后又变成 ready"的矛盾。因此从 PolicyIngestService 里抽出来共用。
 */
public final class ClauseDiagnostics {

    /** 中文数字条款号：与下游 PolicyDocService.split 的正则保持一致 */
    public static final Pattern CLAUSE_CN = Pattern.compile("第[一二三四五六七八九十百零]+条");

    /** 非常规条款号：阿拉伯数字，或 8.1 / 一、 之类 */
    public static final Pattern CLAUSE_ALIEN = Pattern.compile(
            "第\\s*\\d+\\s*条|^[\\p{Zs}\\t]*\\d+(?:\\.\\d+)*\\s*[、.．]", Pattern.MULTILINE);

    /**
     * 行首条款号候选（含以康熙部首书写的“第⼗条”）。
     * <p>先归一化再匹配，用于判断“正文里明明有很多条，但结构层没切出来”的异常。
     */
    public static final Pattern ARTICLE_HEADING = Pattern.compile(
            "^[\\p{Zs}\\t]*第\\s*[一二三四五六七八九十百零〇两\\d]+\\s*条", Pattern.MULTILINE);

    /** ITEM 顶层编号：一、/（一）/1、。用于 ITEM 文档的覆盖率判断，不把正文里的条号引用算进去。 */
    public static final Pattern ITEM_HEADING_CN = Pattern.compile(
            "^[\\p{Zs}\\t]*[一二三四五六七八九十]+\\s*、", Pattern.MULTILINE);
    public static final Pattern ITEM_HEADING_PAREN = Pattern.compile(
            "^[\\p{Zs}\\t]*[（(][一二三四五六七八九十]+[）)]", Pattern.MULTILINE);
    public static final Pattern ITEM_HEADING_NUM = Pattern.compile(
            "^[\\p{Zs}\\t]*\\d+\\s*[、.．]", Pattern.MULTILINE);

    private ClauseDiagnostics() {
    }

    /** 中文条款号占全部条款号候选的比例；没有任何候选时返回 null（不是 0） */
    public static BigDecimal ratio(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String normalized = TextNormalizer.normalize(text);
        int cjk = count(CLAUSE_CN, normalized);
        int alien = count(CLAUSE_ALIEN, normalized);
        if (cjk + alien == 0) {
            return null;
        }
        return BigDecimal.valueOf((double) cjk / (cjk + alien)).setScale(2, RoundingMode.HALF_UP);
    }

    /** 行首“第X条”数量；用于结构层覆盖率诊断，不把正文里的“参见第五条”算进去。 */
    public static int articleHeadingCount(String text) {
        return count(ARTICLE_HEADING, TextNormalizer.normalize(text));
    }

    /**
     * ITEM 文档的顶层编号数量。
     * <p>优先“一、”，没有时再看“（一）”，最后看“1、”，与 StructureScanner 的 itemStartPattern 口径一致。
     */
    public static int itemHeadingCount(String text) {
        String normalized = TextNormalizer.normalize(text);
        int cn = count(ITEM_HEADING_CN, normalized);
        if (cn > 0) return cn;
        int paren = count(ITEM_HEADING_PAREN, normalized);
        if (paren > 0) return paren;
        return count(ITEM_HEADING_NUM, normalized);
    }

    public static int count(Pattern pattern, String text) {
        if (text == null) {
            return 0;
        }
        Matcher m = pattern.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    /** 有候选但中文号占比低，才需要提示人工校正 */
    public static boolean needsReview(BigDecimal ratio, double threshold) {
        return ratio != null && ratio.doubleValue() < threshold;
    }
}
