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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LeasePrecheckNormalizeTest {

    private static final String SINGLE_BRANCHES = "[{\"branch\":\"SINGLE_INTENT\",\"dsl\":[{\"field\":\"bidder_count\",\"op\":\"eq\",\"value\":1}]},"
            + "{\"branch\":\"QUALIFIED_CIRCUMSTANCE\",\"dsl\":[{\"field\":\"single_source_support\",\"op\":\"eq\",\"value\":\"COMPLETE\"}]}]";

    @Test
    void singleBidderAndSingleSourceNegotiationIsLawful() {
        LeasePrecheckService service = new LeasePrecheckService(
                null, null, null, null, null, evaluator(),
                new com.pcmvp.rule.service.EntryGateService("classpath:entry-requirements.yml"));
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

    @Test
    void renewalFactsPreserveNullAndDefaultIsRenewalFalse() {
        LeasePrecheckService service = new LeasePrecheckService(
                null, null, null, null, null, evaluator(),
                new com.pcmvp.rule.service.EntryGateService("classpath:entry-requirements.yml"));
        LeaseDeclaration d = new LeaseDeclaration();
        d.setLeaseTradeMethod("");
        d.setSingleSourceSupport("");
        d.setDirectAgreementSupport("");
        d.setOriginalLeaseAreaSqm(new java.math.BigDecimal("120.50"));
        d.setOriginalLeaseTermMonths(null);
        d.setHasRentFreeClause(null);
        d.setThirdPartyAssessmentStatus("   ");
        Map<String, Object> fact = service.normalize(d);
        assertEquals(false, fact.get("is_renewal"));
        assertEquals(120.5, ((Number) fact.get("original_lease_area_sqm")).doubleValue());
        // 未抽取到保持 null，不转成 false/0：由规则三值判定转黄灯待人工核查
        assertTrue(fact.containsKey("original_lease_term_months"));
        assertEquals(null, fact.get("original_lease_term_months"));
        assertTrue(fact.containsKey("has_rent_free_clause"));
        assertEquals(null, fact.get("has_rent_free_clause"));
        assertEquals(null, fact.get("third_party_assessment_status"));
    }

    @Test
    void subleaseSupportNormalized() {
        LeasePrecheckService service = new LeasePrecheckService(
                null, null, null, null, null, evaluator(),
                new com.pcmvp.rule.service.EntryGateService("classpath:entry-requirements.yml"));
        LeaseDeclaration d = new LeaseDeclaration();
        d.setLeaseTradeMethod("");
        d.setSingleSourceSupport("");
        d.setDirectAgreementSupport("");
        d.setSubleaseSupport("COMPLETE");
        Map<String, Object> fact = service.normalize(d);
        assertEquals("COMPLETE", fact.get("sublease_support"));

        LeaseDeclaration empty = new LeaseDeclaration();
        empty.setLeaseTradeMethod("");
        empty.setSingleSourceSupport("");
        empty.setDirectAgreementSupport("");
        Map<String, Object> emptyFact = service.normalize(empty);
        assertEquals("", emptyFact.get("sublease_support"));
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
