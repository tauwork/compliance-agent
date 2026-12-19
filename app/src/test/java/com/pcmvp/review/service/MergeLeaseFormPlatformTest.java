package com.pcmvp.review.service;

import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.service.DroolsEvalService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * mergeLeaseForm 进场维度派生（字段维度定案 2026-12-14）：
 * 「是否上交易平台」否/未达到 ⇒ NON_PUBLIC（既有派生），
 * 是 ⇒ PUBLIC（本次补齐的镜像派生）；THIRD_PARTY 推不出程序公开性，不派生。
 */
class MergeLeaseFormPlatformTest {

    private final DocumentAuditService service = new DocumentAuditService(
            null, null, null, null, null, null, null, null, null, null, null, null, null);

    @Test
    void onExchangeYesDerivesPublic() {
        Map<String, Object> fact = fact("是");
        assertEquals("PUBLIC", fact.get("lease_method"));
        assertFalse(fact.containsKey("platform_type"));
    }

    @Test
    void onExchangeYesWithPlatformNameDerivesPublicAndPlatform() {
        Map<String, Object> fact = fact("是（深圳市公共资源交易平台）");
        assertEquals("PUBLIC", fact.get("lease_method"));
        assertEquals("SZ_PUBLIC", fact.get("platform_type"));
    }

    @Test
    void onExchangeYesWithThirdPartyPlatformStillPublic() {
        // 表单「是」是用户对「经交易平台公开招租」的程序性断言；第三方只是平台属性修饰
        //（字段维度定案：第三方属公共资源交易平台类目），故仍派生 PUBLIC。
        // 「THIRD_PARTY 推不出」指仅凭 platform_type=THIRD_PARTY 事实反推 lease_method 的场景。
        Map<String, Object> fact = fact("是（第三方交易平台）");
        assertEquals("PUBLIC", fact.get("lease_method"));
        assertEquals("THIRD_PARTY", fact.get("platform_type"));
    }

    @Test
    void onExchangeNoDerivesNonPublic() {
        Map<String, Object> fact = fact("否");
        assertEquals("NON_PUBLIC", fact.get("lease_method"));
        assertEquals("NONE", fact.get("platform_type"));
    }

    @Test
    void onExchangeBelowThresholdDerivesNonPublic() {
        Map<String, Object> fact = fact("未达到规模无需上平台");
        assertEquals("NON_PUBLIC", fact.get("lease_method"));
        assertEquals("NONE", fact.get("platform_type"));
    }

    @Test
    void blankOnExchangeDerivesNothing() {
        Map<String, Object> fact = fact("");
        assertFalse(fact.containsKey("lease_method"));
        assertFalse(fact.containsKey("platform_type"));
    }

    @Test
    void tradeMethodAndLeaseMethodAreWrittenIndependently() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"onExchange\":\"否\",\"leaseTradeMethod\":\"DIRECT_AGREEMENT\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals("NON_PUBLIC", fact.get("lease_method"));
        assertEquals("DIRECT_AGREEMENT", fact.get("lease_trade_method"));
    }

    @Test
    void blankTradeMethodIsNormalizedToUnspecified() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"onExchange\":\"否\",\"leaseTradeMethod\":\"\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals("UNSPECIFIED", fact.get("lease_trade_method"));
    }

    @Test
    void blankFormTradeMethodKeepsAttachmentExtractedTradeMethod() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"leaseTradeMethod\":\"\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        fact.put("lease_trade_method", "SINGLE_SOURCE_NEGOTIATION");
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals("SINGLE_SOURCE_NEGOTIATION", fact.get("lease_trade_method"));
    }

    @Test
    void blankTradeMethodMakesSingleSourceRuleNoMatch() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"leaseTradeMethod\":\"\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        Rule rule = new Rule();
        rule.setCode("D-3-25");
        rule.setName("2个意向承租人采用单一来源谈判");
        rule.setDsl("[{\"field\":\"bidder_count\",\"op\":\"eq\",\"value\":2},"
                + "{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"SINGLE_SOURCE_NEGOTIATION\"},"
                + "{\"field\":\"single_source_lawfulness\",\"op\":\"eq\",\"value\":\"UNVERIFIED\"}]");
        assertEquals(DroolsEvalService.Outcome.NO_MATCH,
                new DroolsEvalService(null, null).outcome(rule, fact));
    }

    @Test
    void explicitIsRenewalWinsOverSignType() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"signType\":\"续签\",\"isRenewal\":false}");
        Map<String, Object> fact = new java.util.HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals(false, fact.get("is_renewal"));
    }

    @Test
    void legacySignTypeMappingStillWorksWithoutExplicitField() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"signType\":\"续签合同\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals(true, fact.get("is_renewal"));
    }

    @Test
    void newRenewalFieldsOnlyWrittenWhenPresent() {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"isRenewal\":true,\"originalLeaseAreaSqm\":200,\"originalLeaseTermMonths\":24,"
                + "\"hasRentFreeClause\":false,\"thirdPartyAssessmentStatus\":\"UNVERIFIABLE\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        fact.put("lease_area_sqm", 180.0);
        assertTrue(service.mergeLeaseForm(doc, fact));
        assertEquals(200.0, fact.get("original_lease_area_sqm"));
        assertEquals(24.0, fact.get("original_lease_term_months"));
        assertEquals(false, fact.get("has_rent_free_clause"));
        assertEquals("UNVERIFIABLE", fact.get("third_party_assessment_status"));
        assertEquals(180.0, fact.get("lease_area_sqm"));

        BizDocument empty = new BizDocument();
        empty.setFormJson("{\"isRenewal\":true}");
        Map<String, Object> fact2 = new java.util.HashMap<>();
        fact2.put("has_rent_free_clause", null);
        fact2.put("third_party_assessment_status", "NOT_PROVIDED");
        assertTrue(service.mergeLeaseForm(empty, fact2));
        // 表单缺省不覆盖附件抽取结果（null 也不写入成默认值）
        assertTrue(fact2.get("has_rent_free_clause") == null);
        assertEquals("NOT_PROVIDED", fact2.get("third_party_assessment_status"));
        assertFalse(fact2.containsKey("original_lease_area_sqm"));
    }

    private Map<String, Object> fact(String onExchange) {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"onExchange\":\"" + onExchange + "\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        return fact;
    }
}
