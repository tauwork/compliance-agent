package com.pcmvp.audit.service;

import com.pcmvp.audit.domain.LeaseDeclaration;
import com.pcmvp.audit.review.PredicateDerivedEvaluator;
import com.pcmvp.rule.domain.RulePredicate;
import com.pcmvp.rule.mapper.RulePredicateMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LeasePrecheckNormalizeTest {

    private static final String SINGLE_BRANCHES = "[{\"branch\":\"SINGLE_INTENT\",\"dsl\":[{\"field\":\"bidder_count\",\"op\":\"eq\",\"value\":1}]},"
            + "{\"branch\":\"QUALIFIED_CIRCUMSTANCE\",\"dsl\":[{\"field\":\"single_source_support\",\"op\":\"eq\",\"value\":\"COMPLETE\"}]}]";

    @Test
    void singleBidderAndSingleSourceNegotiationIsLawful() {
        LeasePrecheckService service = new LeasePrecheckService(
                null, null, null, null, null, evaluator());
        LeaseDeclaration d = new LeaseDeclaration();
        d.setLeaseTradeMethod("SINGLE_SOURCE_NEGOTIATION");
        d.setBidderCount(1);
        d.setSingleSourceSupport("");
        d.setDirectAgreementSupport("");
        Map<String, Object> fact = service.normalize(d);
        assertEquals("", fact.get("single_source_support"));
        assertEquals("", fact.get("direct_agreement_support"));
        assertEquals("LAWFUL", fact.get("single_source_lawfulness"));
    }

    @SuppressWarnings("unchecked")
    private static PredicateDerivedEvaluator evaluator() {
        RulePredicate row = new RulePredicate();
        row.setCode("SINGLE_SOURCE_LAWFUL");
        row.setDerivedField("single_source_lawfulness");
        row.setBranches(SINGLE_BRANCHES);
        row.setAppliesField("lease_trade_method");
        row.setAppliesValue("SINGLE_SOURCE_NEGOTIATION");
        row.setEnabled(true);
        RulePredicateMapper mapper = mock(RulePredicateMapper.class);
        when(mapper.selectList(any())).thenReturn(new ArrayList<>(List.of(row)));
        return new PredicateDerivedEvaluator(mapper);
    }
}
