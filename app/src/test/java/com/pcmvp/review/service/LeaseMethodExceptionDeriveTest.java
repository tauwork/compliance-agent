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

    private static final String SINGLE_BRANCHES = "[{\"branch\":\"SINGLE_INTENT\",\"dsl\":[{\"field\":\"bidder_count\",\"op\":\"eq\",\"value\":1}]}]";

    private final DocumentAuditService service = service();

    @Test
    void legacySupportFormFieldsAreIgnored() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"leaseTradeMethod\":\"SINGLE_SOURCE_NEGOTIATION\","
                + "\"singleSourceSupport\":\"COMPLETE\",\"directAgreementSupport\":\"MISSING\"}");
        Map<String, Object> fact = new HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals("SINGLE_SOURCE_NEGOTIATION", fact.get("lease_trade_method"));
        assertFalse(fact.containsKey("single_source_support"));
        assertFalse(fact.containsKey("direct_agreement_support"));
        service.derive(fact);
        assertEquals("UNVERIFIED", fact.get("single_source_lawfulness"));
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
        fact.put("bidder_count", 1);
        fact.put("single_source_lawfulness", "UNLAWFUL");
        service.derive(fact);
        assertEquals("LAWFUL", fact.get("single_source_lawfulness"));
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
        return new DocumentAuditService(null, null, null, null, null, null, null, null, null, null, evaluator, null, null);
    }
}
