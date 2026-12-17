package com.pcmvp.rule.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 规则命中后处置：true=命中后需人工复核，false=命中即确定违规。
 * 绿不是规则属性。
 */
public final class RuleReviewPolicy {

    private RuleReviewPolicy() {
    }

    /** null 保守视为需人工复核（仅用于读取/展示；写入口必须 require）。 */
    public static boolean requiresReview(Boolean value) {
        return !Boolean.FALSE.equals(value);
    }

    /** 写入口校验：必须显式给出 true/false，否则 400。 */
    public static boolean require(Boolean value, String subject) {
        if (value == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    (subject == null ? "规则" : subject) + "必须明确命中后是否需要人工复核（reviewRequired）");
        }
        return value;
    }

    /** reviewRequired=false 清空提示；true 保留去空白后的提示。 */
    public static String normalizeHint(Boolean reviewRequired, String hint) {
        if (!requiresReview(reviewRequired)) return null;
        if (hint == null || hint.isBlank()) return null;
        return hint.trim();
    }

    /** 写入口校验：需人工复核必须带 checkHint；确定违规必须清空 checkHint。 */
    public static String requireHint(Boolean reviewRequired, String hint, String subject) {
        boolean review = require(reviewRequired, subject);
        if (!review) return null;
        String text = normalizeHint(true, hint);
        if (text == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    (subject == null ? "需人工复核的规则" : subject) + "必须填写人工核查提示（checkHint）");
        }
        return text;
    }

    /**
     * 历史指纹兼容 token：存量 rule_review 指纹/记忆里用“红/黄”作为级别段，
     * 改造后指纹计算继续沿用旧 token，避免已处理待办/已驳回记忆失效。
     * 仅用于指纹、去重键等内部身份，不得对外展示。
     */
    public static String legacyFingerprintToken(Boolean reviewRequired) {
        if (reviewRequired == null) return "";
        return reviewRequired ? "黄" : "红";
    }
}
