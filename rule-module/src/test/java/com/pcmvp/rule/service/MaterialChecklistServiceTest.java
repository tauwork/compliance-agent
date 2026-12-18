package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.MaterialChecklistItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 材料核对模板聚合：一切材料名来自规则 dsl 数据本身，无词表、无政策号。 */
class MaterialChecklistServiceTest {

    private final MaterialChecklistService service = new MaterialChecklistService(null);

    private static Rule rule(long id, String code, String status, String dsl) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setStatus(status);
        r.setEnabled(true);
        r.setDsl(dsl);
        return r;
    }

    @Test
    void submittedRuleProducesRequiredRow() {
        List<MaterialChecklistItem> rows = service.aggregate(List.of(rule(
                1, "D-16-200", "published",
                "[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"出租方案\"}]")));
        assertEquals(1, rows.size());
        assertEquals("出租方案", rows.get(0).materialName());
        assertTrue(rows.get(0).required());
        assertTrue(rows.get(0).contents().isEmpty());
        assertEquals("published", rows.get(0).source());
    }

    @Test
    void statedRuleProducesContent() {
        List<MaterialChecklistItem> rows = service.aggregate(List.of(rule(
                1, "D-16-201", "published",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"出租方案\","
                        + "\"content\":\"拟出租物业地理位置\"}]")));
        assertEquals(1, rows.size());
        assertEquals(List.of("拟出租物业地理位置"), rows.get(0).contents());
    }

    @Test
    void conditionalRuleMarksRowNotRequired() {
        List<MaterialChecklistItem> rows = service.aggregate(List.of(rule(
                1, "D-16-x", "published",
                "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},"
                        + "{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"出租物业租金评估报告\"}]")));
        assertEquals("出租物业租金评估报告", rows.get(0).materialName());
        assertFalse(rows.get(0).required());
    }

    @Test
    void sameMaterialMergesContentsAndDedupes() {
        List<MaterialChecklistItem> rows = service.aggregate(List.of(
                rule(1, "a", "published", "[{\"field\":\"declaration_material\",\"op\":\"stated\","
                        + "\"value\":\"租赁合同\",\"content\":\"违约责任\"}]"),
                rule(2, "b", "published", "[{\"field\":\"declaration_material\",\"op\":\"stated\","
                        + "\"value\":\"租赁合同\",\"content\":\"违约责任\"}]"),
                rule(3, "c", "published", "[{\"field\":\"declaration_material\",\"op\":\"stated\","
                        + "\"value\":\"租赁合同\",\"content\":\"租赁用途\"}]"),
                rule(4, "d", "published", "[{\"field\":\"declaration_material\",\"op\":\"submitted\","
                        + "\"value\":\"租赁合同\"}]")));
        assertEquals(1, rows.size());
        assertEquals(List.of("违约责任", "租赁用途"), rows.get(0).contents());
        assertTrue(rows.get(0).required(), "无条件 submitted 规则使该材料必交");
    }

    @Test
    void draftSourceYieldsToPublished() {
        List<MaterialChecklistItem> rows = service.aggregate(List.of(
                rule(1, "a", "draft", "[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"出租方案\"}]"),
                rule(2, "b", "published", "[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"出租方案\"}]")));
        assertEquals("published", rows.get(0).source());
    }

    @Test
    void nonMaterialRulesIgnored() {
        List<MaterialChecklistItem> rows = service.aggregate(List.of(
                rule(1, "a", "published", "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"}]"),
                rule(2, "b", "published", "not-json")));
        assertTrue(rows.isEmpty());
    }

    @Test
    void malformedMaterialConditionSkipped() {
        List<MaterialChecklistItem> rows = service.aggregate(List.of(
                rule(1, "a", "published", "[{\"field\":\"declaration_material\",\"op\":\"submitted\"}]"),
                rule(2, "b", "published", "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\"}]"),
                rule(3, "c", "published", "[{\"field\":\"declaration_material\",\"op\":\"unknown_op\",\"value\":\"X\"}]")));
        assertEquals(1, rows.size());
        assertEquals("租赁合同", rows.get(0).materialName());
    }

    @Test
    void mergedAndIneffectiveRulesAreExcluded() {
        Rule ineffective = rule(1, "D-3-36", "published",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\",\"content\":\"修缮责任\"}]");
        ineffective.setEffective(false);
        Rule merged = rule(2, "D-3-37", "published",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\",\"content\":\"租赁期限\"}]");
        merged.setEffective(false);
        merged.setMergedInto(1L);
        Rule duplicate = rule(3, "D-3-38", "published",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\",\"content\":\"违约责任\"}]");
        duplicate.setMergedInto(1L);
        assertTrue(service.aggregate(List.of(ineffective, merged, duplicate)).isEmpty());
    }

    @Test
    void blankScenarioReturnsEmpty() {
        assertTrue(service.materialChecklist(" ", false, null).isEmpty());
    }

    @Test
    void leaseScenarioWithoutSegmentReturnsEmpty() {
        assertTrue(service.materialChecklist("lease", false, null).isEmpty());
    }
}
