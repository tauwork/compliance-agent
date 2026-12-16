package com.pcmvp.audit.review;

import com.pcmvp.rule.domain.RulePredicate;
import com.pcmvp.rule.mapper.RulePredicateMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PredicateDerivedEvaluatorTest {

    private static final String SINGLE_BRANCHES = "[{\"branch\":\"SINGLE_INTENT\",\"dsl\":[{\"field\":\"bidder_count\",\"op\":\"eq\",\"value\":1}]},"
            + "{\"branch\":\"QUALIFIED_CIRCUMSTANCE\",\"dsl\":[{\"field\":\"single_source_support\",\"op\":\"eq\",\"value\":\"COMPLETE\"}]}]";

    @Test
    void appliesFieldMismatchDoesNotProduceDerivedField() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_trade_method", "OPEN_BIDDING");
        fact.put("bidder_count", 1);
        fact.put("single_source_lawfulness", "LAWFUL");
        evaluator(singleRow()).evaluate(fact);
        assertFalse(fact.containsKey("single_source_lawfulness"));
    }

    @Test
    void quantityBranchHitsGivesLawful() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_trade_method", "SINGLE_SOURCE_NEGOTIATION");
        fact.put("bidder_count", 1);
        evaluator(singleRow()).evaluate(fact);
        assertEquals("LAWFUL", fact.get("single_source_lawfulness"));
    }

    @Test
    void supportCompleteGivesLawful() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_trade_method", "SINGLE_SOURCE_NEGOTIATION");
        fact.put("bidder_count", 2);
        fact.put("single_source_support", "COMPLETE");
        evaluator(singleRow()).evaluate(fact);
        assertEquals("LAWFUL", fact.get("single_source_lawfulness"));
    }

    @Test
    void supportMissingAndQuantityNotMetGivesUnlawful() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_trade_method", "SINGLE_SOURCE_NEGOTIATION");
        fact.put("bidder_count", 2);
        fact.put("single_source_support", "MISSING");
        evaluator(singleRow()).evaluate(fact);
        assertEquals("UNLAWFUL", fact.get("single_source_lawfulness"));
    }

    @Test
    void supportAbsentAndQuantityNotMetGivesUnverified() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_trade_method", "SINGLE_SOURCE_NEGOTIATION");
        fact.put("bidder_count", 2);
        evaluator(singleRow()).evaluate(fact);
        assertEquals("UNVERIFIED", fact.get("single_source_lawfulness"));
    }

    @Test
    void allBranchesDefinitelyFalseGivesUnlawful() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_trade_method", "SINGLE_SOURCE_NEGOTIATION");
        fact.put("bidder_count", 2);
        fact.put("single_source_support", "MISSING");
        evaluator(singleRow()).evaluate(fact);
        assertEquals("UNLAWFUL", fact.get("single_source_lawfulness"));
        assertFalse(fact.containsKey("direct_agreement_lawfulness"));
    }

    private static RulePredicate singleRow() {
        RulePredicate row = new RulePredicate();
        row.setCode("SINGLE_SOURCE_LAWFUL");
        row.setDerivedField("single_source_lawfulness");
        row.setBranches(SINGLE_BRANCHES);
        row.setAppliesField("lease_trade_method");
        row.setAppliesValue("SINGLE_SOURCE_NEGOTIATION");
        row.setEnabled(true);
        return row;
    }

    @SuppressWarnings("unchecked")
    private static PredicateDerivedEvaluator evaluator(RulePredicate... rows) {
        RulePredicateMapper mapper = mock(RulePredicateMapper.class);
        when(mapper.selectList(any())).thenReturn(new ArrayList<>(List.of(rows)));
        return new PredicateDerivedEvaluator(mapper);
    }
}
