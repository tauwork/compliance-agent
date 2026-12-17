package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleReviewPolicyTest {

    @Test
    void requireRejectsNull() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> RuleReviewPolicy.require(null, "规则"));
        assertEquals(400, ex.getStatusCode().value());
    }

    @Test
    void requireHintClearsCertainViolationAndDemandsHintForReview() {
        assertNull(RuleReviewPolicy.requireHint(false, "不应保留", "规则"));
        assertEquals("请核实例外", RuleReviewPolicy.requireHint(true, " 请核实例外 ", "规则"));
        assertThrows(ResponseStatusException.class,
                () -> RuleReviewPolicy.requireHint(true, "  ", "规则"));
    }

    @Test
    void nullMeansReviewAndLegacyTokenStaysRedYellow() {
        assertTrue(RuleReviewPolicy.requiresReview(null));
        assertTrue(RuleReviewPolicy.requiresReview(true));
        assertFalse(RuleReviewPolicy.requiresReview(false));
        assertEquals("", RuleReviewPolicy.legacyFingerprintToken(null));
        assertEquals("黄", RuleReviewPolicy.legacyFingerprintToken(true));
        assertEquals("红", RuleReviewPolicy.legacyFingerprintToken(false));
    }
}
