package com.pcmvp.policy.structure.parser;

/**
 * 条内结构解析的输入。
 *
 * <p>只依赖 JDK，不依赖 MyBatis/Spring，便于单测和 shadow 导出。
 */
public record ClauseText(
        Long policyId,
        Long clauseId,
        String clauseKey,
        String clauseNo,
        String content
) {
}
