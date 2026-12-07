package com.pcmvp.policy.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PolicyLibraryScenarioTest {

    @Test
    void mapsStandardThreeAssetsLibraries() {
        assertEquals("asset", PolicyService.scenarioOfLibraryName("资产处置"));
        assertEquals("guarantee", PolicyService.scenarioOfLibraryName("对外担保"));
        assertEquals("lease", PolicyService.scenarioOfLibraryName("资产租赁"));
    }

    @Test
    void ignoresWhitespaceWhenMatching() {
        assertEquals("lease", PolicyService.scenarioOfLibraryName(" 资产 租赁 "));
    }

    @Test
    void customOrMissingLibraryHasNoScenario() {
        assertNull(PolicyService.scenarioOfLibraryName("未归类"));
        assertNull(PolicyService.scenarioOfLibraryName("财务制度"));
        assertNull(PolicyService.scenarioOfLibraryName(null));
    }
}
