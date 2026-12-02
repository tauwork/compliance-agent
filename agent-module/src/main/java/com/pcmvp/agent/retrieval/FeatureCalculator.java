package com.pcmvp.agent.retrieval;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 特征计算：不依赖向量分，保证语义通道失败时门禁行为仍可复用。 */
public final class FeatureCalculator {

    private static final Pattern CLAUSE_NO = Pattern.compile("第[一二三四五六七八九十百零〇0-9]+条");
    private static final List<String> DOMAIN_TERMS = List.of(
            "进场", "挂牌", "评估", "决议", "成交", "转让", "处置", "担保", "租赁",
            "豁免", "批准", "备案", "有效期", "账面价值", "非公开协议", "重新评估",
            "交易机构", "产权交易", "竞价", "租金", "反担保");

    private FeatureCalculator() {
    }

    public static SearchFeatures compute(String question, List<String> queryTerms, ChunkRow row) {
        String content = row.content() == null ? "" : row.content();
        String heading = row.heading() == null ? "" : row.heading();
        List<String> terms = queryTerms == null ? List.of() : queryTerms.stream()
                .filter(t -> t != null && t.length() >= 2).distinct().toList();
        int hit = 0;
        for (String t : terms) {
            if (content.contains(t) || heading.contains(t)) hit++;
        }
        double coverage = terms.isEmpty() ? 0.0 : (double) hit / terms.size();

        String compact = compact(question);
        boolean phraseHit = false;
        for (int len = Math.min(8, compact.length()); len >= 4; len--) {
            boolean any = false;
            for (int i = 0; i + len <= compact.length(); i++) {
                if (content.contains(compact.substring(i, i + len))) {
                    any = true;
                    break;
                }
            }
            if (any) {
                phraseHit = true;
                break;
            }
        }

        boolean fieldHit = false;
        Matcher m = CLAUSE_NO.matcher(question == null ? "" : question);
        if (m.find()) {
            String clauseNo = m.group();
            fieldHit = clauseNo.equals(row.clauseNo()) || heading.contains(clauseNo);
        }

        boolean hasDomain = false;
        boolean domainMatched = false;
        for (String d : DOMAIN_TERMS) {
            if (question != null && question.contains(d)) {
                hasDomain = true;
                if (content.contains(d) || heading.contains(d)) {
                    domainMatched = true;
                }
            }
        }
        boolean domainConsistent = !hasDomain || domainMatched;
        boolean intentUnmatchable = hasDomain && !domainMatched;
        return new SearchFeatures(coverage, phraseHit, fieldHit, domainConsistent, intentUnmatchable);
    }

    private static String compact(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }
}
