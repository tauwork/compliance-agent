package com.pcmvp.agent.retrieval;

import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidenceGateTest {

    @Test
    void shadowOnlyRecords() {
        SearchProperties props = new SearchProperties();
        props.setGateMode("shadow");
        props.setGateThreshold(0.35);
        EvidenceGate gate = new EvidenceGate(props);
        SearchFeatures f = new SearchFeatures(0.1, false, false, false, true);
        EvidenceGate.Decision d = gate.decide(f, 0.1);
        assertFalse(d.reject());
        assertTrue(d.reason().startsWith("shadow:"));
    }

    @Test
    void onRejectsOnlyWhenAllConditionsMet() {
        SearchProperties props = new SearchProperties();
        props.setGateMode("on");
        props.setGateThreshold(0.35);
        EvidenceGate gate = new EvidenceGate(props);
        assertTrue(gate.decide(new SearchFeatures(0.1, false, false, false, true), 0.1).reject());
        // 短语命中则不拒答
        assertFalse(gate.decide(new SearchFeatures(0.1, true, false, false, true), 0.1).reject());
        // rerank 分高则不拒答
        assertFalse(gate.decide(new SearchFeatures(0.1, false, false, false, true), 0.9).reject());
        // 覆盖率够则不拒答
        assertFalse(gate.decide(new SearchFeatures(0.9, false, false, false, true), 0.1).reject());
    }

    @Test
    void offNeverRejects() {
        SearchProperties props = new SearchProperties();
        props.setGateMode("off");
        EvidenceGate gate = new EvidenceGate(props);
        assertFalse(gate.decide(new SearchFeatures(0, false, false, false, true), 0.0).reject());
    }
}
