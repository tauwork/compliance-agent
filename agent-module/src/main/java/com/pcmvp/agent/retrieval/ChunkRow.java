package com.pcmvp.agent.retrieval;

/** 候选分片的展示/特征字段：一次 join 取回，避免 N+1。 */
public record ChunkRow(
        long id,
        long policyId,
        String policyTitle,
        String docNo,
        Long clauseId,
        String clauseNo,
        String unitType,
        int partNo,
        String heading,
        Integer page,
        String content
) {
}
