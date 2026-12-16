package com.pcmvp.review.service;

import com.pcmvp.review.domain.BizDocument;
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
            null, null, null, null, null, null, null, null, null, null, null);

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

    private Map<String, Object> fact(String onExchange) {
        BizDocument doc = new BizDocument();
        doc.setFormJson("{\"onExchange\":\"" + onExchange + "\"}");
        Map<String, Object> fact = new java.util.HashMap<>();
        assertTrue(service.mergeLeaseForm(doc, fact));
        return fact;
    }
}
