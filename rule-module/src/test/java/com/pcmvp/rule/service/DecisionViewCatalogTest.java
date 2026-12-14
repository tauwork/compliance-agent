package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 判定点目录加载与自洽：18 点顺序、路径顺序、点级适用条件、发布归点校验。 */
class DecisionViewCatalogTest {

    private final DecisionViewCatalog catalog = new DecisionViewCatalog("classpath:lease-decision-view.yml");

    @Test
    void scenarioCoversLeaseOnly() {
        assertEquals("lease", catalog.scenario());
        assertTrue(catalog.covers("lease"));
        assertFalse(catalog.covers("asset"));
        assertFalse(catalog.covers("guarantee"));
    }

    @Test
    void eighteenPointsInNarrativeOrder() {
        List<String> codes = catalog.points().stream().map(DecisionViewCatalog.NamedCode::getCode).toList();
        assertEquals(18, codes.size());
        assertEquals("ADMISSION", codes.get(0));
        assertEquals("PATH_GATE", codes.get(1));
        assertEquals("COMPANY_SYSTEM", codes.get(codes.size() - 1));
    }

    @Test
    void pathsKeepDeclaredOrder() {
        List<String> keys = List.copyOf(catalog.paths().keySet());
        assertEquals("PLATFORM_REQUIRED", keys.get(0));
        assertEquals("SINGLE_BID_AGREEMENT", keys.get(keys.size() - 1));
        assertEquals(5, keys.size());
    }

    @Test
    void subjectGroups() {
        assertEquals("GOV_UNIT", catalog.subjectGroupOf("GOV_UNIT").orElseThrow());
        assertEquals("GOV_UNIT", catalog.subjectGroupOf("INST_PUBLIC").orElseThrow());
        assertEquals("COLLECTIVE", catalog.subjectGroupOf("COLLECTIVE_ENTERPRISE").orElseThrow());
        assertTrue(catalog.subjectGroupOf("WHOEVER").isEmpty());
        assertTrue(catalog.subjectGroupOf("").isEmpty());
    }

    @Test
    void pointApplicabilityLoaded() {
        DecisionViewCatalog.ApplicabilityBean platformNotice = catalog.applicabilityOf("PLATFORM_NOTICE");
        assertEquals(List.of("PLATFORM_REQUIRED", "DIRECT_SINGLE_SOURCE", "SINGLE_BID_AGREEMENT"), platformNotice.getPaths());
        assertEquals("REGISTRATION", catalog.applicabilityOf("BELOW_THRESHOLD").getRoleRequired());
        assertEquals("APPRAISAL", catalog.applicabilityOf("APPRAISAL").getFactEq().get("bid_base_type"));
        assertEquals(List.of("asset_ledger"), catalog.applicabilityOf("IDLE").getDocumentTypes());
        assertNull(catalog.applicabilityOf("ADMISSION"));
    }

    @Test
    void publishValidationRejectsUnknownPoint() {
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> catalog.requireKnownPoint(null));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> catalog.requireKnownPoint("NOT_A_POINT"));
        assertEquals("PATH_GATE", catalog.requireKnownPoint(" PATH_GATE "));
        assertNull(catalog.normalizeRole(null));
        assertEquals("THRESHOLD", catalog.normalizeRole("THRESHOLD"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> catalog.normalizeRole("NO_SUCH_ROLE"));
    }
}
