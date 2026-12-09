package com.pcmvp.agent.service;

import com.pcmvp.rule.service.RuleCanonical;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleCanonicalTest {

    @Test
    void sameStandardIgnoresConditionOrder() {
        String left = "[{\"field\":\"a\",\"op\":\"eq\",\"value\":\"X\"},{\"field\":\"b\",\"op\":\"gt\",\"value\":1}]";
        String right = "[{\"field\":\"b\",\"op\":\"gt\",\"value\":1},{\"field\":\"a\",\"op\":\"eq\",\"value\":\"X\"}]";
        assertTrue(RuleCanonical.same(left, right));
        assertEquals(RuleCanonical.fingerprint("basis", "1"), RuleCanonical.fingerprint("basis", "1"));
    }

    @Test
    void narrowerNeedsEveryWiderConditionPlusOne() {
        String wide = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60}]";
        String narrow = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60},{\"field\":\"funding_source\",\"op\":\"eq\",\"value\":\"FISCAL\"}]";
        String other = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]";
        assertTrue(RuleCanonical.narrower(narrow, wide));
        assertFalse(RuleCanonical.narrower(other, wide));
        assertFalse(RuleCanonical.narrower(wide, narrow));
    }
}
