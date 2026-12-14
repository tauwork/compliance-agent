package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.Rule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 材料核对原语 submitted/stated 的解释器语义：
 * 行缺失/未确认为 true 即命中（fail-closed）；规则数据残缺不判定；前置条件字段照常生效。
 */
class DroolsEvalServiceMaterialTest {

    private final DroolsEvalService service = new DroolsEvalService(null, null);

    private static Map<String, Object> cond(String op, String value, String content) {
        var c = new java.util.HashMap<String, Object>();
        c.put("field", "declaration_material");
        c.put("op", op);
        if (value != null) c.put("value", value);
        if (content != null) c.put("content", content);
        return c;
    }

    @Test
    void submittedHitsWhenRowMissing() {
        assertTrue(service.match(List.of(cond("submitted", "出租方案", null)), Map.of()));
    }

    @Test
    void submittedHitsWhenNotSubmitted() {
        assertTrue(service.match(List.of(cond("submitted", "出租方案", null)),
                Map.of("material:出租方案", false)));
    }

    @Test
    void submittedPassesWhenSubmitted() {
        assertFalse(service.match(List.of(cond("submitted", "出租方案", null)),
                Map.of("material:出租方案", true)));
    }

    @Test
    void statedHitsWhenRowMissingOrContentAbsent() {
        assertTrue(service.match(List.of(cond("stated", "租赁合同", "违约责任")), Map.of()));
        assertTrue(service.match(List.of(cond("stated", "租赁合同", "违约责任")),
                Map.of("material_content:租赁合同:违约责任", false)));
    }

    @Test
    void statedPassesWhenContentPresent() {
        assertFalse(service.match(List.of(cond("stated", "租赁合同", "违约责任")),
                Map.of("material_content:租赁合同:违约责任", true)));
    }

    @Test
    void malformedConditionNeverHits() {
        assertFalse(service.match(List.of(cond("submitted", "", null)), Map.of()));
        assertFalse(service.match(List.of(cond("stated", "租赁合同", "")), Map.of()));
        assertFalse(service.match(List.of(cond("submitted", null, null)), Map.of()));
    }

    @Test
    void preconditionFieldStillApplies() {
        var conditional = List.of(
                Map.<String, Object>of("field", "lease_method", "op", "eq", "value", "NON_PUBLIC"),
                cond("submitted", "出租物业租金评估报告", null));
        assertFalse(service.match(conditional, Map.of("lease_method", "PUBLIC")));
        assertFalse(service.match(conditional,
                Map.of("lease_method", "NON_PUBLIC", "material:出租物业租金评估报告", true)));
        assertTrue(service.match(conditional, Map.of("lease_method", "NON_PUBLIC")));
    }

    @Test
    void isMaterialRuleDetectsDeclarationMaterialCondition() {
        var material = new Rule();
        material.setDsl("[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"出租方案\"}]");
        assertTrue(service.isMaterialRule(material));
        var mixed = new Rule();
        mixed.setDsl("[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},"
                + "{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"出租方案\",\"content\":\"产权情况\"}]");
        assertTrue(service.isMaterialRule(mixed));
    }

    @Test
    void isMaterialRuleFalseForPlainRulesAndBadDsl() {
        var plain = new Rule();
        plain.setDsl("[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"}]");
        assertFalse(service.isMaterialRule(plain));
        var bad = new Rule();
        bad.setDsl("not-json");
        assertFalse(service.isMaterialRule(bad));
        var blank = new Rule();
        blank.setDsl(null);
        assertFalse(service.isMaterialRule(blank));
        assertFalse(service.isMaterialRule(null));
    }
}
