package com.pcmvp.rule.service;

/** 本次命中结论色，只表示红/黄，与规则属性解耦。 */
public final class HitSeverity {

    public static final String RED = "红";
    public static final String YELLOW = "黄";

    private HitSeverity() {
    }

    public static String fromReviewRequired(Boolean reviewRequired) {
        return RuleReviewPolicy.requiresReview(reviewRequired) ? YELLOW : RED;
    }

    public static String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        if (RED.equals(v) || "RED".equalsIgnoreCase(v)) return RED;
        if (YELLOW.equals(v) || "YELLOW".equalsIgnoreCase(v)) return YELLOW;
        return null;
    }

    public static boolean isRed(String value) {
        return RED.equals(normalize(value));
    }

    public static boolean isYellow(String value) {
        return YELLOW.equals(normalize(value));
    }
}
