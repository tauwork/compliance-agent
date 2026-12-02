package com.pcmvp.agent.retrieval;

/** 通道候选：只产出 chunkId 与名次，特征与门禁在通道之外。 */
public record Candidate(long chunkId, String channel, int rank, double rawScore) {
}
