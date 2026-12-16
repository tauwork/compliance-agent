package com.pcmvp.policy.classify;

import com.pcmvp.rule.model.LeaseSegment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 租赁条线识别：判断政策内容更像政府物业租赁还是集体物业租赁。
 *
 * <p>纯关键词确定性判定，不调用 LLM：
 * 标题命中直接判定；正文同类关键词命中 ≥ 2 次判定；双侧都命中返回 UNKNOWN 交人工确认；都没命中返回 UNKNOWN 不阻断。
 * <p>「国有资产」「街道」在两类政策正文里都可能高频出现，会推高 UNKNOWN 比例，这是预期行为：
 * 机制上不阻断，验收按"提示人工确认"通过。
 */
@Component
public class LeaseSegmentDetector {

    public static final String UNKNOWN = "UNKNOWN";

    private static final List<String> GOVERNMENT_KEYWORDS = List.of(
            "政府物业", "行政事业单位", "市本级", "财政部门", "机关事务", "区财政局", "国有资产");

    private static final List<String> COLLECTIVE_KEYWORDS = List.of(
            "集体企业", "股份合作公司", "集体资产", "股东（代表）大会", "街道", "区集体资产管理局", "集体经济");

    /** 正文同类关键词达到该次数才判定，低于该次数只作证据展示。 */
    private static final int BODY_HIT_THRESHOLD = 2;

    /**
     * @param segment   GOVERNMENT / COLLECTIVE / UNKNOWN
     * @param confidence 判定置信度：标题命中 0.9，正文计数命中 0.7，未判定 0
     * @param evidence  依据片段
     * @param warnings  可读提示
     */
    public record Detection(String segment, double confidence, List<String> evidence, List<String> warnings) {
    }

    /**
     * 所选条线与检测结果的对照结果。
     *
     * @param conflict none（一致或非租赁子库）/ warning（检测不出，提示人工确认）/ block（强冲突）
     */
    public record Check(String selected, String detected, String conflict,
                        List<String> warnings, List<String> evidence) {
    }

    public Detection detect(String title, String text, List<String> clauses) {
        String safeTitle = title == null ? "" : title;
        StringBuilder body = new StringBuilder(text == null ? "" : text);
        if (clauses != null) {
            for (String clause : clauses) {
                if (clause != null) {
                    body.append('\n').append(clause);
                }
            }
        }
        String bodyText = body.toString();

        List<String> govTitleHits = hits(GOVERNMENT_KEYWORDS, safeTitle);
        List<String> colTitleHits = hits(COLLECTIVE_KEYWORDS, safeTitle);
        List<String> govBodyHits = hits(GOVERNMENT_KEYWORDS, bodyText);
        List<String> colBodyHits = hits(COLLECTIVE_KEYWORDS, bodyText);
        int govBodyCount = occurrences(GOVERNMENT_KEYWORDS, bodyText);
        int colBodyCount = occurrences(COLLECTIVE_KEYWORDS, bodyText);

        List<String> evidence = new ArrayList<>();
        govTitleHits.forEach(k -> evidence.add("标题命中政府物业关键词：" + k));
        colTitleHits.forEach(k -> evidence.add("标题命中集体物业关键词：" + k));
        govBodyHits.forEach(k -> evidence.add("正文命中政府物业关键词：" + k
                + "（" + occurrencesOf(k, bodyText) + " 次）"));
        colBodyHits.forEach(k -> evidence.add("正文命中集体物业关键词：" + k
                + "（" + occurrencesOf(k, bodyText) + " 次）"));

        boolean government = !govTitleHits.isEmpty() || govBodyCount >= BODY_HIT_THRESHOLD;
        boolean collective = !colTitleHits.isEmpty() || colBodyCount >= BODY_HIT_THRESHOLD;
        List<String> warnings = new ArrayList<>();

        if (government && collective) {
            warnings.add("同时命中政府物业与集体物业关键词，无法自动判定条线，请人工确认");
            return new Detection(UNKNOWN, 0.3, evidence, warnings);
        }
        if (government) {
            return new Detection(LeaseSegment.GOVERNMENT.name(),
                    govTitleHits.isEmpty() ? 0.7 : 0.9, evidence, warnings);
        }
        if (collective) {
            return new Detection(LeaseSegment.COLLECTIVE.name(),
                    colTitleHits.isEmpty() ? 0.7 : 0.9, evidence, warnings);
        }
        warnings.add("未识别到租赁条线关键词，请人工确认条线");
        return new Detection(UNKNOWN, 0.0, evidence, warnings);
    }

    /** 对照所选条线与检测结果；所选条线为空（非租赁子库）时不做条线校验。 */
    public Check check(String selectedSegment, String title, String text, List<String> clauses) {
        Detection detection = detect(title, text, clauses);
        List<String> warnings = new ArrayList<>(detection.warnings());
        String selected = selectedSegment == null || selectedSegment.isBlank() ? null : selectedSegment;
        String conflict = "none";
        if (selected != null) {
            if (UNKNOWN.equals(detection.segment())) {
                conflict = "warning";
            } else if (!selected.equals(detection.segment())) {
                conflict = "block";
                warnings.add("内容更像" + label(detection.segment()) + "，当前选择的是"
                        + label(selected) + "，请切换子库");
            }
        }
        return new Check(selected, detection.segment(), conflict, warnings, detection.evidence());
    }

    public static String label(String segment) {
        if (segment == null || segment.isBlank()) {
            return "未标注条线";
        }
        if (UNKNOWN.equals(segment)) {
            return "未识别条线";
        }
        try {
            return LeaseSegment.valueOf(segment).label();
        } catch (IllegalArgumentException e) {
            return segment;
        }
    }

    private static List<String> hits(List<String> keywords, String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                out.add(keyword);
            }
        }
        return out;
    }

    private static int occurrences(List<String> keywords, String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (String keyword : keywords) {
            total += occurrencesOf(keyword, text);
        }
        return total;
    }

    private static int occurrencesOf(String keyword, String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int total = 0;
        int from = 0;
        while ((from = text.indexOf(keyword, from)) >= 0) {
            total++;
            from += keyword.length();
        }
        return total;
    }
}
