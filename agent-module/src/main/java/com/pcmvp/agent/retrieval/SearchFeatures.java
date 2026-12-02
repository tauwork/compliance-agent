package com.pcmvp.agent.retrieval;

/** 通道之外的可解释特征：覆盖率 / 短语命中 / 字段命中 / 领域一致性 / 意图词是否命中。 */
public record SearchFeatures(
        double coverage,
        boolean phraseHit,
        boolean fieldHit,
        boolean domainConsistent,
        boolean intentUnmatchable
) {
}
