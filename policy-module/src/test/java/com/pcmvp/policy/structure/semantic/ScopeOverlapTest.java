package com.pcmvp.policy.structure.semantic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScopeOverlapTest {

    @Test
    void governmentAndCollectiveStayApart() {
        assertFalse(ScopeOverlap.together(scope(16, List.of("深圳市本级"), "GOVERNMENT_UNIT"),
                scope(20, List.of("南山区"), "COLLECTIVE_ENTERPRISE")));
    }

    @Test
    void districtAndCityCollectiveShareNanshan() {
        PolicyScope district = scope(17, List.of("南山区"), "COLLECTIVE_ENTERPRISE");
        PolicyScope city = scope(20, List.of("深圳市", "南山区"), "COLLECTIVE_ENTERPRISE");
        assertTrue(ScopeOverlap.together(district, city));
        assertEquals("集体企业 · 南山区", ScopeOverlap.label(district, city));
    }

    private static PolicyScope scope(long id, List<String> covers, String subject) {
        return new PolicyScope(id, "p", null, 1, covers.get(0), covers,
                List.of(subject), List.of("COLLECTIVE_PROPERTY"), List.of("LEASE"), null, null);
    }
}
