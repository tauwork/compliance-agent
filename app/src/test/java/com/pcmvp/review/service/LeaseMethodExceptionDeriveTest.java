package com.pcmvp.review.service;

import com.pcmvp.audit.review.PredicateDerivedEvaluator;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.rule.domain.RulePredicate;
import com.pcmvp.rule.mapper.RulePredicateMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LeaseMethodExceptionDeriveTest {

    private static final String SINGLE_BRANCHES = "[{\"branch\":\"SINGLE_INTENT\",\"dsl\":[{\"field\":\"bidder_count\",\"op\":\"eq\",\"value\":1}]},"
            + "{\"branch\":\"QUALIFIED_CIRCUMSTANCE\",\"dsl\":[{\"field\":\"single_source_support\",\"op\":\"eq\",\"value\":\"COMPLETE\"}]}]";

    private final DocumentAuditService service = service();

    @Test
    void formSupportCompleteAndSingleSourceGivesLawful() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"leaseTradeMethod\":\"SINGLE_SOURCE_NEGOTIATION\",\"singleSourceSupport\":\"COMPLETE\"}");
        Map<String, Object> fact = new HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals("COMPLETE", fact.get("single_source_support"));
        service.derive(fact);
        assertEquals("LAWFUL", fact.get("single_source_lawfulness"));
    }

    @Test
    void openBiddingDoesNotProduceExceptionDerivedField() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"leaseTradeMethod\":\"OPEN_BIDDING\"}");
        Map<String, Object> fact = new HashMap<>();
        fact.put("single_source_lawfulness", "LAWFUL");
        assertTrue(service.mergeLeaseForm(doc, fact));
        service.derive(fact);
        assertFalse(fact.containsKey("single_source_lawfulness"));
    }

    @Test
    void llmExtractedDerivedFieldIsOverwrittenByDeterministicEvaluation() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_trade_method", "SINGLE_SOURCE_NEGOTIATION");
        fact.put("bidder_count", 2);
        fact.put("single_source_support", "COMPLETE");
        fact.put("single_source_lawfulness", "UNLAWFUL");
        service.derive(fact);
        assertEquals("LAWFUL", fact.get("single_source_lawfulness"));
    }

    @Test
    void invalidSupportValueIsNotWritten() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"singleSourceSupport\":\"YES\",\"directAgreementSupport\":\"MISSING\"}");
        Map<String, Object> fact = new HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertFalse(fact.containsKey("single_source_support"));
        assertEquals("MISSING", fact.get("direct_agreement_support"));
    }

    @SuppressWarnings("unchecked")
    private static DocumentAuditService service() {
        RulePredicate row = new RulePredicate();
        row.setCode("SINGLE_SOURCE_LAWFUL");
        row.setDerivedField("single_source_lawfulness");
        row.setBranches(SINGLE_BRANCHES);
        row.setAppliesField("lease_trade_method");
        row.setAppliesValue("SINGLE_SOURCE_NEGOTIATION");
        row.setEnabled(true);
        RulePredicateMapper mapper = mock(RulePredicateMapper.class);
        when(mapper.selectList(any())).thenReturn(new ArrayList<>(List.of(row)));
        PredicateDerivedEvaluator evaluator = new PredicateDerivedEvaluator(mapper);
        return new DocumentAuditService(null, null, null, null, null, null, null, null, null, null, evaluator, null);
    }
}
