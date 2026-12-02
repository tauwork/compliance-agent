package com.pcmvp.agent.retrieval;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RetrievalTimingsTest {

    @Test
    void builderKeepsNestedStagesAndNonNegativeTotal() {
        RetrievalTimings timings = RetrievalTimings.builder()
                .lapPolicyLoad()
                .lapTokenize()
                .lapStructured()
                .lapLexical()
                .lapSemantic()
                .lapFusion()
                .lapChunkLoad()
                .lapFeatures()
                .lapRerank()
                .lapGate()
                .build();

        assertTrue(timings.totalMs() >= 0);
        assertTrue(timings.policyLoadMs() >= 0);
        assertTrue(timings.gateMs() >= 0);
    }

    @Test
    void withTotalKeepsStageBreakdown() {
        RetrievalTimings base = RetrievalTimings.empty().withTotalMs(12.5);

        assertTrue(base.totalMs() >= 12.5);
        assertTrue(base.rerankMs() >= 0);
    }
}
