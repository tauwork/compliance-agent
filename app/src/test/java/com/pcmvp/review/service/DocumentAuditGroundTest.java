package com.pcmvp.review.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DocumentAuditGroundTest {

    @Test
    void citedRedKeepsRed() {
        assertEquals("RED", DocumentAuditService.groundResult("RED", List.of(hit("红", "租期不得超过二十年"))));
    }

    @Test
    void missingQuoteBecomesYellow() {
        assertEquals("YELLOW", DocumentAuditService.groundResult("RED", List.of(hit("红", ""))));
        assertEquals("YELLOW", DocumentAuditService.groundResult("UNDETERMINED", List.of()));
    }

    @Test
    void citedYellowStandsWhenRedHasNoQuote() {
        assertEquals("YELLOW", DocumentAuditService.groundResult("RED", List.of(
                hit("红", ""),
                hit("黄", "超过十年应当说明"))));
    }

    @Test
    void noHitsStaysGreen() {
        assertEquals("PASS", DocumentAuditService.groundResult("PASS", List.of()));
    }

    @Test
    void unconfiguredStaysUnconfigured() {
        assertEquals("UNCONFIGURED", DocumentAuditService.groundResult("UNCONFIGURED", List.of()));
    }

    @Test
    void yellowFromUndeterminedApplicableRulesIsNotDowngraded() {
        Map<String, Object> gap = Map.of("status", "gap", "name", "待人工核查", "advice", "缺少：原租赁合同出租面积");
        assertEquals("YELLOW", DocumentAuditService.groundResult("YELLOW", List.of(gap)));
        assertEquals("YELLOW", DocumentAuditService.groundResult("YELLOW", List.of()));
    }

    private static Map<String, Object> hit(String severity, String quote) {
        return Map.of("status", "hit", "severity", severity, "quote", quote);
    }
}
