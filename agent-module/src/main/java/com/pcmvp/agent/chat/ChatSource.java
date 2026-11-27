package com.pcmvp.agent.chat;

/**
 * 问答依据（写入 agent_message.sources 的 JSON 快照）。
 * <p>index 从 1 开始，与正文中的 [n] 一一对应；旧消息没有 index 时前端按数组下标兜底。
 */
public record ChatSource(
        int index,
        Long policyId,
        String policy,
        Long clauseId,
        String clauseNo,
        Long chunkId,
        Integer partNo,
        String unitType,
        String heading,
        Integer page,
        String content,
        double score) {

    public static ChatSource of(int index, ChatHit hit) {
        return new ChatSource(index, hit.policyId(), hit.policyTitle(), hit.clauseId(),
                hit.clauseNo(), hit.chunkId(), hit.partNo(), hit.unitType(), hit.heading(),
                hit.page(), hit.content(), round(hit.score()));
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
