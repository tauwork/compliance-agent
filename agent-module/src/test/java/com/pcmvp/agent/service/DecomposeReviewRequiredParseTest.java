package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecomposeReviewRequiredParseTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void parsesBooleanAndStringReviewRequired() throws Exception {
        assertFalse(DecomposeService.parseReviewRequired(om.readTree("{\"reviewRequired\":false}")));
        assertTrue(DecomposeService.parseReviewRequired(om.readTree("{\"reviewRequired\":true}")));
        assertFalse(DecomposeService.parseReviewRequired(om.readTree("{\"reviewRequired\":\"false\"}")));
        assertTrue(DecomposeService.parseReviewRequired(om.readTree("{\"reviewRequired\":\"true\"}")));
    }

    @Test
    void missingFieldFallsBackToLegacySeverityThenReview() throws Exception {
        assertTrue(DecomposeService.parseReviewRequired(om.readTree("{\"severity\":\"黄\"}")));
        assertTrue(DecomposeService.parseReviewRequired(om.readTree("{\"severity\":\"YELLOW\"}")));
        assertFalse(DecomposeService.parseReviewRequired(om.readTree("{\"severity\":\"红\"}")));
        assertFalse(DecomposeService.parseReviewRequired(om.readTree("{\"severity\":\"RED\"}")));
        assertTrue(DecomposeService.parseReviewRequired(om.readTree("{}")));
        assertTrue(DecomposeService.parseReviewRequired(om.readTree("{\"severity\":\"蓝\"}")));
    }

    @Test
    void certainViolationClearsCheckHint() throws Exception {
        assertNull(DecomposeService.parseCheckHint(
                om.readTree("{\"reviewRequired\":false,\"checkHint\":\"不应保留\"}"), false));
        assertEquals("请核实例外", DecomposeService.parseCheckHint(
                om.readTree("{\"checkHint\":\" 请核实例外 \"}"), true));
        assertTrue(DecomposeService.normalizeDraftReviewRequired(null));
        assertFalse(DecomposeService.normalizeDraftReviewRequired(false));
    }
}
