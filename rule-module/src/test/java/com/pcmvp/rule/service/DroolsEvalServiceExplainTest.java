package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.RuleHit;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * explain 逐条件对照与 match/evalRules 判定同源：逐行 pass 与整体命中结论必须一致，
 * 展示层（decisionView 命中明细）与判定引擎永不漂移。单测不连库（rule_version 走 fallback）。
 */
class DroolsEvalServiceExplainTest {

    private final DroolsEvalService eval = new DroolsEvalService(null, null);

    private static Rule rule(String code, String dsl) {
        Rule r = new Rule();
        r.setId(1L);
        r.setCode(code);
        r.setName(code);
        r.setDsl(dsl);
        return r;
    }

    @Test
    void allPassEqualsHit() {
        Rule r = rule("T-1", "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                + "{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\",\"RESIDENTIAL\"]}]");
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_area_sqm", 4500);
        fact.put("property_use", "COMMERCIAL");
        List<Map<String, Object>> rows = eval.explain(r, fact);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(x -> Boolean.TRUE.equals(x.get("pass"))));
        assertEquals(4500, rows.get(0).get("actual"));
        assertEquals("COMMERCIAL", rows.get(1).get("actual"));
        // 同源：全 pass ⇔ evalRules 命中
        assertEquals(1, eval.evalRules(List.of(fact), List.of(r)).size());
    }

    @Test
    void failedConditionMarksRowNotPass() {
        Rule r = rule("T-2", "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                + "{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\",\"RESIDENTIAL\"]}]");
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_area_sqm", 2000);
        fact.put("property_use", "OFFICE");
        List<Map<String, Object>> rows = eval.explain(r, fact);
        assertEquals(2, rows.size());
        assertFalse((Boolean) rows.get(0).get("pass"));
        assertFalse((Boolean) rows.get(1).get("pass"));
        assertTrue(eval.evalRules(List.of(fact), List.of(r)).isEmpty());
    }

    @Test
    void notInAndLtFieldCarryActualOther() {
        Rule r = rule("T-3", "[{\"field\":\"property_use\",\"op\":\"not_in\",\"value\":[\"RESIDENTIAL\"]},"
                + "{\"field\":\"monthly_rent\",\"op\":\"lt_field\",\"value\":\"appraised_rent\"}]");
        Map<String, Object> fact = new HashMap<>();
        fact.put("property_use", "COMMERCIAL");
        fact.put("monthly_rent", 30);
        fact.put("appraised_rent", 50);
        List<Map<String, Object>> rows = eval.explain(r, fact);
        assertEquals(2, rows.size());
        assertTrue((Boolean) rows.get(0).get("pass"));
        assertEquals(List.of("RESIDENTIAL"), rows.get(0).get("value"));
        assertTrue((Boolean) rows.get(1).get("pass"));
        assertEquals("appraised_rent", rows.get(1).get("value"));
        assertEquals(50, rows.get(1).get("actualOther"));
    }

    @Test
    void materialPrimitivesExposeDerivedKeyActual() {
        Rule submitted = rule("T-4", "[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"招租方案\"}]");
        // 材料未提交 → 条件成立（fail-closed 命中），actual 为派生键核对结果
        List<Map<String, Object>> rows = eval.explain(submitted, new HashMap<>());
        assertEquals(1, rows.size());
        assertTrue((Boolean) rows.get(0).get("pass"));
        assertNull(rows.get(0).get("actual"));

        Rule stated = rule("T-5", "[{\"field\":\"declaration_material\",\"op\":\"stated\","
                + "\"value\":\"招租方案\",\"content\":\"底价依据\"}]");
        Map<String, Object> fact = new HashMap<>();
        fact.put("material_content:招租方案:底价依据", Boolean.FALSE);
        List<Map<String, Object>> statedRows = eval.explain(stated, fact);
        assertEquals(1, statedRows.size());
        assertTrue((Boolean) statedRows.get(0).get("pass"));
        assertEquals(Boolean.FALSE, statedRows.get(0).get("actual"));
        assertEquals("底价依据", statedRows.get(0).get("content"));
    }

    @Test
    void guardsReturnEmptyRows() {
        assertTrue(eval.explain(null, new HashMap<>()).isEmpty());
        assertTrue(eval.explain(rule("T-6", "[]"), new HashMap<>()).isEmpty());
        assertTrue(eval.explain(rule("T-7", "not-json"), new HashMap<>()).isEmpty());
        assertTrue(eval.explain(rule("T-8", "[]"), null).isEmpty());
    }
}
