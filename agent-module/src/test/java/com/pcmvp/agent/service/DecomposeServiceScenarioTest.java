package com.pcmvp.agent.service;

import com.pcmvp.policy.domain.Policy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DecomposeServiceScenarioTest {

    @Test
    void mapsPolicyLibraryToScenario() {
        assertEquals("asset", DecomposeService.scenarioOf(policy(1L)));
        assertEquals("guarantee", DecomposeService.scenarioOf(policy(2L)));
        assertEquals("lease", DecomposeService.scenarioOf(policy(3L)));
        assertNull(DecomposeService.scenarioOf(policy(4L)), "未归类库不预设场景，交给未归集规则集");
        assertNull(DecomposeService.scenarioOf(policy(null)));
    }

    private static Policy policy(Long libraryId) {
        Policy policy = new Policy();
        policy.setLibraryId(libraryId);
        return policy;
    }
}
