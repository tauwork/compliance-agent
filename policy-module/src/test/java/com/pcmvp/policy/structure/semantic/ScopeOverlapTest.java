package com.pcmvp.policy.structure.semantic;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 重叠提示已退化为有效期判断：两政策均有效期内即提示，文案只含标题与生效日期。 */
class ScopeOverlapTest {

    @Test
    void bothEffectiveOverlap() {
        ScopeOverlap.Scope a = new ScopeOverlap.Scope(1, "海城市物业租赁管理办法", null, null);
        ScopeOverlap.Scope b = new ScopeOverlap.Scope(2, "云溪股份有限公司物业租赁管理制度",
                LocalDate.of(2024, 1, 1), null);
        assertTrue(ScopeOverlap.together(a, b));
        assertTrue(ScopeOverlap.label(a, b).contains("海城市物业租赁管理办法"));
        assertTrue(ScopeOverlap.label(a, b).contains("2024-01"));
        assertTrue(ScopeOverlap.label(a, b).contains("管辖范围可能重叠"));
    }

    @Test
    void expiredPolicyNeverOverlaps() {
        ScopeOverlap.Scope a = new ScopeOverlap.Scope(1, "A办法", null, null);
        ScopeOverlap.Scope expired = new ScopeOverlap.Scope(3, "C制度", null, LocalDate.of(2020, 1, 1));
        assertFalse(ScopeOverlap.together(a, expired));
        assertFalse(ScopeOverlap.together(a, null));
        assertFalse(ScopeOverlap.together(null, expired));
    }

    @Test
    void labelWithoutCounterpart() {
        ScopeOverlap.Scope a = new ScopeOverlap.Scope(1, "A办法", LocalDate.of(2023, 6, 1), null);
        assertEquals("《A办法》（2023-06生效）", ScopeOverlap.label(a, null));
        assertEquals("《B制度》（未注明生效）", ScopeOverlap.label(null,
                new ScopeOverlap.Scope(2, "B制度", null, null)));
        assertEquals("未限定适用范围", ScopeOverlap.label(null, null));
    }
}
