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
            "第\\s*\\d+\\s*条|^\\s*\\d+(?:\\.\\d+)*\\s*[、.．]", Pattern.MULTILINE);

    private ClauseDiagnostics() {
    }

    /** 中文条款号占全部条款号候选的比例；没有任何候选时返回 null（不是 0） */
    public static BigDecimal ratio(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        int cjk = count(CLAUSE_CN, text);
        int alien = count(CLAUSE_ALIEN, text);
        if (cjk + alien == 0) {
            return null;
        }
        return BigDecimal.valueOf((double) cjk / (cjk + alien)).setScale(2, RoundingMode.HALF_UP);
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
