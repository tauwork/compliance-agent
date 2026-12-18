package com.pcmvp.audit.review;

import com.pcmvp.policy.overlay.OverlayUnit;
import com.pcmvp.policy.overlay.SuppressedOverlay;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DroolsEvalService;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 租赁分层叠加的 decisionView：按执行单元输出，基线/覆盖层/异常字段齐备。 */
class DecisionViewAssemblerOverlayTest {

    private final DroolsEvalService eval = new DroolsEvalService(null, null);
    private final DecisionViewAssembler assembler =
            new DecisionViewAssembler(null, null, eval, new RuleHitEvidence(eval));

    private static Rule rule(long id, String code, String tier, String owner, boolean reviewRequired,
                             String dsl) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setName(code + " 规则");
        r.setTier(tier);
        r.setOwnerCompanyKey(owner);
        r.setReviewRequired(reviewRequired);
        r.setClauseRef("第五条");
        r.setDsl(dsl);
        return r;
    }

    private static Map<String, Object> fact(int area) {
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("lease_area_sqm", area);
        fact.put("lease_method", "NON_PUBLIC");
        return fact;
    }

    private static AuditVerdict verdict(List<RuleHit> hits, List<String> gaps, OverlayResult overlay) {
        return new AuditVerdict("YELLOW", "[]", hits, "{}", gaps, List.of(),
                List.of(1L, 5L), List.of(), overlay);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> view, String key) {
        return (List<Map<String, Object>>) view.get(key);
    }

    @Test
    void stricterCompanyHitCarriesBaselineAndHintEvenWhenBaselineNotHit() {
        Rule base = rule(100L, "D-1-2", "PUBLIC", null, true,
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        Rule company = rule(200L, "D-5-11", "COMPANY", "众冠", true,
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        OverlayUnit unit = new OverlayUnit("lease|COLLECTIVE|LEASING|", "branch-1", company,
                "COMPANY", "众冠", base, "STRICTER", List.of(company, base), List.of());
        OverlayResult overlay = new OverlayResult(List.of(unit),
                Map.of("D-5-11", false), Set.of("D-5-11"),
                Map.of("D-5-11", DroolsEvalService.Outcome.MATCH), Map.of(), List.of());
        List<RuleHit> hits = List.of(new RuleHit("D-5-11", company.getName(), "黄", 0));

        Map<String, Object> view = assembler.build(fact(4000), verdict(hits, List.of(), overlay),
                hits, List.of(company, base), Map.of(200L, 5L, 100L, 1L),
                Map.of(200L, "公司核查提示", 100L, "公共核查提示"));

        List<Map<String, Object>> hitRows = list(view, "hitRules");
        assertEquals(1, hitRows.size());
        Map<String, Object> row = hitRows.get(0);
        assertEquals("D-5-11", row.get("code"));
        assertEquals("COMPANY", row.get("tier"));
        assertEquals("众冠", row.get("ownerCompanyKey"));
        assertEquals("lease|COLLECTIVE|LEASING|", row.get("obligationKey"));
        assertEquals("branch-1", row.get("branchKey"));
        assertEquals("D-1-2", ((Map<?, ?>) row.get("baseline")).get("code"));
        assertEquals("STRICTER", row.get("baselineRelation"));
        assertEquals(false, row.get("baselineHit"));
        assertTrue(((List<?>) row.get("overlays")).isEmpty());
        assertTrue(list(view, "unhitRules").isEmpty());

        List<Map<String, Object>> advisories = list(view, "advisories");
        assertEquals(1, advisories.size());
        assertEquals("D-5-11", advisories.get(0).get("code"));
        assertEquals("公司核查提示", advisories.get(0).get("checkHint"));
        assertEquals("D-1-2", ((Map<?, ?>) advisories.get(0).get("baseline")).get("code"));
        assertEquals(false, advisories.get(0).get("baselineHit"));
    }

    @Test
    void widerCompanyRuleAppearsOnlyInOverlaysAndAnomalies() {
        Rule base = rule(100L, "D-1-2", "PUBLIC", null, false,
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        Rule wider = rule(200L, "D-5-20", "COMPANY", "众冠", false,
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        SuppressedOverlay suppressed = new SuppressedOverlay(wider, "众冠", "LOOSER",
                SuppressedOverlay.WIDER_THAN_PUBLIC_BASELINE);
        OverlayUnit unit = new OverlayUnit("lease|COLLECTIVE|LEASING|", "branch-1", base,
                "PUBLIC", null, base, "EQUAL", List.of(base), List.of(suppressed));
        OverlayResult overlay = new OverlayResult(List.of(unit),
                Map.of("D-1-2", true), Set.of("D-1-2"),
                Map.of("D-1-2", DroolsEvalService.Outcome.MATCH), Map.of(), List.of(suppressed));
        List<RuleHit> hits = List.of(new RuleHit("D-1-2", base.getName(), "红", 0));

        Map<String, Object> view = assembler.build(fact(4000), verdict(hits, List.of(), overlay),
                hits, List.of(base, wider), Map.of(100L, 1L, 200L, 5L), Map.of());

        List<Map<String, Object>> hitRows = list(view, "hitRules");
        assertEquals(1, hitRows.size());
        assertEquals("D-1-2", hitRows.get(0).get("code"));
        assertEquals("PUBLIC", hitRows.get(0).get("tier"));
        assertNull(hitRows.get(0).get("ownerCompanyKey"));
        List<Map<?, ?>> rowOverlays = (List<Map<?, ?>>) hitRows.get(0).get("overlays");
        assertEquals(1, rowOverlays.size());
        assertEquals("D-5-20", rowOverlays.get(0).get("code"));
        assertEquals("LOOSER", rowOverlays.get(0).get("relation"));
        assertEquals("WIDER_THAN_PUBLIC_BASELINE", rowOverlays.get(0).get("anomaly"));
        assertTrue(list(view, "unhitRules").isEmpty());

        List<Map<String, Object>> anomalies = list(view, "overlayAnomalies");
        assertEquals(1, anomalies.size());
        assertEquals("D-5-20", anomalies.get(0).get("code"));
        assertEquals("众冠", anomalies.get(0).get("ownerCompanyKey"));
        assertEquals("WIDER_THAN_PUBLIC_BASELINE", anomalies.get(0).get("anomaly"));
        assertEquals("D-1-2", ((Map<?, ?>) anomalies.get(0).get("baseline")).get("code"));
    }

    @Test
    void twoBranchesWithSameObligationStaySeparateRows() {
        Rule area = rule(100L, "D-1-1", "PUBLIC", null, true,
                "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"商业\",\"住宅\"]}]");
        Rule rent = rule(101L, "D-1-3", "PUBLIC", null, true,
                "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50}]");
        OverlayUnit areaUnit = new OverlayUnit("lease|COLLECTIVE|LEASING|", "branch-area", area,
                "PUBLIC", null, area, "EQUAL", List.of(area), List.of());
        OverlayUnit rentUnit = new OverlayUnit("lease|COLLECTIVE|LEASING|", "branch-rent", rent,
                "PUBLIC", null, rent, "EQUAL", List.of(rent), List.of());
        OverlayResult overlay = new OverlayResult(List.of(areaUnit, rentUnit), Map.of(),
                Set.of("D-1-1", "D-1-3"),
                Map.of("D-1-1", DroolsEvalService.Outcome.MATCH,
                        "D-1-3", DroolsEvalService.Outcome.MATCH),
                Map.of(), List.of());
        List<RuleHit> hits = List.of(new RuleHit("D-1-1", area.getName(), "黄", 0),
                new RuleHit("D-1-3", rent.getName(), "黄", 0));

        Map<String, Object> view = assembler.build(fact(4000), verdict(hits, List.of(), overlay),
                hits, List.of(area, rent), Map.of(100L, 1L, 101L, 1L), Map.of());

        List<Map<String, Object>> hitRows = list(view, "hitRules");
        assertEquals(2, hitRows.size());
        assertEquals(hitRows.get(0).get("obligationKey"), hitRows.get(1).get("obligationKey"));
        assertFalse(hitRows.get(0).get("branchKey").equals(hitRows.get(1).get("branchKey")));
    }

    @Test
    void undeterminedUnitProducesSingleAdvisoryWithBaselineFields() {
        Rule base = rule(100L, "D-1-2", "PUBLIC", null, true,
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000}]");
        Rule company = rule(200L, "D-5-11", "COMPANY", "众冠", true,
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000}]");
        OverlayUnit unit = new OverlayUnit("lease|COLLECTIVE|LEASING|", "branch-1", company,
                "COMPANY", "众冠", base, "STRICTER", List.of(company, base), List.of());
        OverlayResult overlay = new OverlayResult(List.of(unit),
                Map.of("D-5-11", false), Set.of(),
                Map.of("D-5-11", DroolsEvalService.Outcome.UNDETERMINED),
                Map.of("D-5-11", List.of("lease_area_sqm")), List.of());
        List<String> gaps = List.of("D-5-11 D-5-11 规则（黄灯 · 需人工复核），缺少：面积（㎡）");

        Map<String, Object> view = assembler.build(Map.of(), verdict(List.of(), gaps, overlay),
                List.of(), List.of(company, base), Map.of(200L, 5L, 100L, 1L), Map.of());

        assertTrue(list(view, "hitRules").isEmpty());
        List<Map<String, Object>> advisories = list(view, "advisories");
        assertEquals(1, advisories.size());
        Map<String, Object> adv = advisories.get(0);
        assertEquals("D-5-11", adv.get("code"));
        assertEquals("MISSING_FACT", adv.get("reason"));
        assertEquals(List.of("lease_area_sqm"), adv.get("missing"));
        assertEquals("COMPANY", adv.get("tier"));
        assertEquals("D-1-2", ((Map<?, ?>) adv.get("baseline")).get("code"));
        assertEquals("STRICTER", adv.get("baselineRelation"));
        assertEquals(false, adv.get("baselineHit"));
    }
}
