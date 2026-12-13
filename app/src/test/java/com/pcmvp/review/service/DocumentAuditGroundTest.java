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
    void missingQuoteDoesNotTurnIntoGreen() {
        assertEquals("UNDETERMINED", DocumentAuditService.groundResult("RED", List.of(hit("红", ""))));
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

    private static Map<String, Object> hit(String severity, String quote) {
        return Map.of("status", "hit", "severity", severity, "quote", quote);
    }
}
