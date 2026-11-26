package com.pcmvp.policy.structure.model;

/**
 * 条款：引用单位。
 * <p>content 必须是 sourceText 的连续子串，charStart/charEnd 指向原文半开区间 [start, end)。
 * <p>clauseKey 形如 {@code 12:第5条:2}：policyId + 归一化条号（中文数字转阿拉伯）+ occurrence，
 * 重复条号靠 occurrence 区分。
 */
public record ClauseUnit(
        String clauseKey,
        String clauseNo,
        String title,
        String content,
        String path,
        int order,
        int charStart,
        int charEnd,
        Integer page,
        Integer line,
        String locator,
        String contentHash
) {
}
