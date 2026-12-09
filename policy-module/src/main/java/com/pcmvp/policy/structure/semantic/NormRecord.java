package com.pcmvp.policy.structure.semantic;

/**
 * 一条 norm。证据坐标是 clause.content 的半开区间，并且必须落在所属节点内部。
 * modality 用 PROHIBITION，节点 role 仍用 VIOLATION，避免两套角色词。
 */
public record NormRecord(
        long policyId,
        long clauseId,
        String nodeKey,
        String normKey,
        int seq,
        String modality,
        String subject,
        String action,
        String objectText,
        String condition,
        String exceptionText,
        String threshold,
        String evidenceText,
        int evidenceCharStart,
        int evidenceCharEnd
) {
}
