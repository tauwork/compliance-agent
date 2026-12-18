package com.pcmvp.policy.overlay;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.service.RuleMergeKey;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 公共/公司分层叠加规划：支配、基线、压制与分支并存。 */
class RuleOverlayPlannerTest {

    private static final String AREA_5000_NON_PUBLIC =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_3000_GT_NON_PUBLIC =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_3000_GTE_NON_PUBLIC =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_5000_GTE_NON_PUBLIC =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_5000_GT_NON_PUBLIC =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String RENT_50 =
            "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String ANNUAL_300 =
            "[{\"field\":\"annual_rent\",\"op\":\"gt\",\"value\":300},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String USE_AREA =
            "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"商业\",\"住宅\"]},"
                    + "{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";

    private final RuleOverlayPlanner planner = new RuleOverlayPlanner();

    private final Map<Long, Clause> clauses = new LinkedHashMap<>();
    private final Map<Long, Policy> policies = new LinkedHashMap<>();

    private void policy(long id, String ownerCompanyKey) {
        Policy p = new Policy();
        p.setId(id);
        p.setTitle("政策" + id);
        p.setOwnerCompanyKey(ownerCompanyKey);
        p.setOwnerCompany(ownerCompanyKey == null ? null : ownerCompanyKey + "有限公司");
        policies.put(id, p);
    }

    private Clause clause(long id, long policyId, String title) {
        Clause c = new Clause();
        c.setId(id);
        c.setPolicyId(policyId);
        c.setTitle(title);
        c.setContent("正文");
        clauses.put(id, c);
        return c;
    }

    private Rule rule(long id, String code, long clauseId, String tier, String owner,
                      String dsl, boolean reviewRequired) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setName(code + " " + tier);
        r.setClauseId(clauseId);
        r.setScenario("lease");
        r.setLeaseSegment("COLLECTIVE");
        r.setTier(tier);
        r.setOwnerCompanyKey(owner);
        r.setDsl(dsl);
        r.setReviewRequired(reviewRequired);
        r.setStatus("published");
        r.setEnabled(true);
        return r;
    }

    private Rule publicRule(long id, String code, long clauseId, String dsl) {
        return rule(id, code, clauseId, RuleMergeKey.PUBLIC, null, dsl, true);
    }

    private Rule companyRule(long id, String code, long clauseId, String owner, String dsl) {
        return rule(id, code, clauseId, RuleMergeKey.COMPANY, owner, dsl, true);
    }

    @Test
    void companyStricterExecutesCompanyWithPublicBaseline() {
        policy(1L, null);
        policy(5L, "众冠");
        clause(11L, 1L, "集体资产对外招租");
        clause(51L, 5L, "集体资产对外招租");
        Rule base = publicRule(100L, "D-1-2", 11L, AREA_5000_NON_PUBLIC);
        Rule stricter = companyRule(200L, "D-5-11", 51L, "众冠", AREA_3000_GT_NON_PUBLIC);

        List<OverlayUnit> units = planner.plan(List.of(stricter, base), clauses, policies);

        assertEquals(1, units.size());
        OverlayUnit unit = units.get(0);
        assertEquals("D-5-11", unit.executionRule().getCode());
        assertEquals(RuleMergeKey.COMPANY, unit.tier());
        assertEquals("众冠", unit.ownerCompanyKey());
        assertEquals("D-1-2", unit.baselineRule().getCode());
        assertEquals(OverlayUnit.STRICTER, unit.baselineRelation());
        assertEquals(List.of("D-5-11", "D-1-2"),
                unit.sourceRules().stream().map(Rule::getCode).toList());
        assertTrue(unit.suppressedOverlays().isEmpty());
        assertEquals("lease|COLLECTIVE|LEASING|", unit.obligationKey());
        assertNotNull(unit.branchKey());
        assertTrue(unit.branchKey().startsWith(unit.obligationKey()));
    }

    @Test
    void companyWiderThanPublicIsSuppressedAndPublicExecutes() {
        policy(1L, null);
        policy(5L, "众冠");
        clause(11L, 1L, "集体资产对外招租");
        clause(51L, 5L, "集体资产对外招租");
        Rule base = publicRule(100L, "D-1-2", 11L, AREA_3000_GTE_NON_PUBLIC);
        Rule wider = companyRule(200L, "D-5-20", 51L, "众冠", AREA_5000_GTE_NON_PUBLIC);

        List<OverlayUnit> units = planner.plan(List.of(wider, base), clauses, policies);

        assertEquals(1, units.size());
        OverlayUnit unit = units.get(0);
        assertEquals("D-1-2", unit.executionRule().getCode());
        assertEquals(RuleMergeKey.PUBLIC, unit.tier());
        assertNull(unit.ownerCompanyKey());
        assertEquals(OverlayUnit.EQUAL, unit.baselineRelation());
        assertEquals(List.of("D-1-2"), unit.sourceRules().stream().map(Rule::getCode).toList());
        assertEquals(1, unit.suppressedOverlays().size());
        SuppressedOverlay suppressed = unit.suppressedOverlays().get(0);
        assertEquals("D-5-20", suppressed.rule().getCode());
        assertEquals("众冠", suppressed.ownerCompanyKey());
        assertEquals("LOOSER", suppressed.relation());
        assertEquals(SuppressedOverlay.WIDER_THAN_PUBLIC_BASELINE, suppressed.anomaly());
    }

    @Test
    void equalStrictnessExecutesCompanyWithPublicAsParallelSource() {
        policy(1L, null);
        policy(5L, "众冠");
        clause(11L, 1L, "集体资产对外招租");
        clause(51L, 5L, "集体资产对外招租");
        Rule base = publicRule(100L, "D-1-2", 11L, AREA_5000_NON_PUBLIC);
        Rule equal = companyRule(200L, "D-5-11", 51L, "众冠", AREA_5000_NON_PUBLIC);

        List<OverlayUnit> units = planner.plan(List.of(base, equal), clauses, policies);

        assertEquals(1, units.size());
        OverlayUnit unit = units.get(0);
        assertEquals("D-5-11", unit.executionRule().getCode());
        assertEquals("D-1-2", unit.baselineRule().getCode());
        assertEquals(OverlayUnit.EQUAL, unit.baselineRelation());
        assertEquals(List.of("D-5-11", "D-1-2"),
                unit.sourceRules().stream().map(Rule::getCode).toList());
        assertTrue(unit.suppressedOverlays().isEmpty());
    }

    @Test
    void incomparableBranchesUnderSameObligationCoexist() {
        policy(1L, null);
        clause(11L, 1L, "集体资产对外招租");
        Rule area = publicRule(100L, "D-1-1", 11L, USE_AREA);
        Rule rent = publicRule(101L, "D-1-3", 11L, RENT_50);

        List<OverlayUnit> units = planner.plan(List.of(area, rent), clauses, policies);

        assertEquals(2, units.size());
        assertEquals(Set.of("D-1-1", "D-1-3"),
                units.stream().map(u -> u.executionRule().getCode()).collect(Collectors.toSet()));
        assertEquals(1, units.stream().map(OverlayUnit::obligationKey).distinct().count());
        assertEquals(2, units.stream().map(OverlayUnit::branchKey).distinct().count());
        for (OverlayUnit unit : units) {
            assertEquals(unit.executionRule().getCode(), unit.baselineRule().getCode());
            assertEquals(OverlayUnit.EQUAL, unit.baselineRelation());
        }
    }

    @Test
    void companyBranchWithoutComparablePublicBaselineRunsIndependently() {
        policy(1L, null);
        policy(5L, "众冠");
        clause(11L, 1L, "集体资产对外招租");
        clause(51L, 5L, "集体资产对外招租");
        Rule publicRent = publicRule(100L, "D-1-3", 11L, RENT_50);
        Rule companyAnnual = companyRule(200L, "D-5-12", 51L, "众冠", ANNUAL_300);

        List<OverlayUnit> units = planner.plan(List.of(companyAnnual, publicRent), clauses, policies);

        assertEquals(2, units.size());
        OverlayUnit companyUnit = units.stream()
                .filter(u -> "D-5-12".equals(u.executionRule().getCode())).findFirst().orElseThrow();
        assertEquals("D-5-12", companyUnit.executionRule().getCode());
        assertNull(companyUnit.baselineRule());
        assertEquals(OverlayUnit.NO_BASELINE, companyUnit.baselineRelation());
        assertTrue(companyUnit.suppressedOverlays().isEmpty());
        OverlayUnit publicUnit = units.stream()
                .filter(u -> "D-1-3".equals(u.executionRule().getCode())).findFirst().orElseThrow();
        assertEquals("D-1-3", publicUnit.baselineRule().getCode());
        assertEquals(OverlayUnit.EQUAL, publicUnit.baselineRelation());
        assertEquals(1, units.stream().map(OverlayUnit::obligationKey).distinct().count());
        assertNotEquals(companyUnit.branchKey(), publicUnit.branchKey());
    }

    @Test
    void comparableDuplicatePublicRulesKeepOneExecutionRuleDeterministically() {
        policy(1L, null);
        clause(11L, 1L, "集体资产对外招租");
        Rule first = publicRule(10L, "D-1-2", 11L, AREA_5000_NON_PUBLIC);
        Rule second = publicRule(20L, "D-1-9", 11L, AREA_5000_NON_PUBLIC);

        List<OverlayUnit> units = planner.plan(List.of(second, first), clauses, policies);

        assertEquals(1, units.size());
        OverlayUnit unit = units.get(0);
        assertEquals("D-1-2", unit.executionRule().getCode());
        assertEquals(List.of("D-1-2", "D-1-9"),
                unit.sourceRules().stream().map(Rule::getCode).toList());
        assertEquals(OverlayUnit.EQUAL, unit.baselineRelation());

        List<OverlayUnit> reversed = planner.plan(List.of(first, second), clauses, policies);
        assertEquals(1, reversed.size());
        assertEquals(unit.branchKey(), reversed.get(0).branchKey());
        assertEquals(unit.sourceRules().stream().map(Rule::getCode).toList(),
                reversed.get(0).sourceRules().stream().map(Rule::getCode).toList());
    }

    @Test
    void ruleWithoutClauseIdBecomesLegacySingleUnit() {
        policy(5L, "众冠");
        Rule legacy = rule(300L, "D-5-L", 0L, RuleMergeKey.COMPANY, "众冠", ANNUAL_300, true);
        legacy.setClauseId(null);

        List<OverlayUnit> units = planner.plan(List.of(legacy), clauses, policies);

        assertEquals(1, units.size());
        OverlayUnit unit = units.get(0);
        assertEquals("D-5-L", unit.executionRule().getCode());
        assertEquals(RuleMergeKey.COMPANY, unit.tier());
        assertEquals("众冠", unit.ownerCompanyKey());
        assertNull(unit.baselineRule());
        assertEquals(OverlayUnit.NO_BASELINE, unit.baselineRelation());
        assertEquals(List.of(legacy), unit.sourceRules());
    }

    @Test
    void missingRuleLayerFallsBackToPolicyOwnerForPriority() {
        policy(1L, null);
        policy(5L, "众冠");
        clause(11L, 1L, "集体资产对外招租");
        clause(51L, 5L, "集体资产对外招租");
        Rule base = publicRule(100L, "D-1-2", 11L, AREA_5000_NON_PUBLIC);
        base.setTier(null);
        Rule equal = companyRule(200L, "D-5-11", 51L, null, AREA_5000_NON_PUBLIC);
        equal.setTier(null);
        equal.setOwnerCompanyKey(null);

        List<OverlayUnit> units = planner.plan(List.of(base, equal), clauses, policies);

        assertEquals(1, units.size());
        OverlayUnit unit = units.get(0);
        assertEquals("D-5-11", unit.executionRule().getCode());
        assertEquals(RuleMergeKey.COMPANY, unit.tier());
        assertEquals("众冠", unit.ownerCompanyKey());
        assertEquals("D-1-2", unit.baselineRule().getCode());
        assertEquals(OverlayUnit.EQUAL, unit.baselineRelation());
    }

    @Test
    void compareWithBaselineReportsRelationAndAnomaly() {
        policy(1L, null);
        policy(5L, "众冠");
        clause(11L, 1L, "集体资产对外招租");
        clause(51L, 5L, "集体资产对外招租");
        Rule base = publicRule(100L, "D-1-2", 11L, AREA_5000_GTE_NON_PUBLIC);
        Rule wider = companyRule(200L, "D-5-20", 51L, "众冠", AREA_5000_GT_NON_PUBLIC);
        Rule stricter = companyRule(201L, "D-5-11", 51L, "众冠", AREA_3000_GT_NON_PUBLIC);
        List<Rule> all = List.of(base, wider, stricter);

        BaselineComparison widerCmp = planner.compareWithBaseline(wider, all, clauses, policies);
        assertTrue(widerCmp.hasBaseline());
        assertEquals("D-1-2", widerCmp.baselineRule().getCode());
        assertEquals("LOOSER", widerCmp.relation());
        assertEquals(SuppressedOverlay.WIDER_THAN_PUBLIC_BASELINE, widerCmp.anomaly());

        BaselineComparison stricterCmp = planner.compareWithBaseline(stricter, all, clauses, policies);
        assertTrue(stricterCmp.hasBaseline());
        assertEquals("D-1-2", stricterCmp.baselineRule().getCode());
        assertEquals("STRICTER", stricterCmp.relation());
        assertNull(stricterCmp.anomaly());

        Rule noBaseline = companyRule(202L, "D-5-12", 51L, "众冠", ANNUAL_300);
        BaselineComparison none = planner.compareWithBaseline(noBaseline, List.of(base, noBaseline),
                clauses, policies);
        assertFalse(none.hasBaseline());
        assertEquals(OverlayUnit.NO_BASELINE, none.relation());
        assertNull(none.anomaly());

        BaselineComparison publicCmp = planner.compareWithBaseline(base, all, clauses, policies);
        assertFalse(publicCmp.hasBaseline());
    }

    @Test
    void planIsStableRegardlessOfInputOrder() {
        policy(1L, null);
        policy(5L, "众冠");
        clause(11L, 1L, "集体资产对外招租");
        clause(51L, 5L, "集体资产对外招租");
        Rule base = publicRule(100L, "D-1-2", 11L, AREA_5000_NON_PUBLIC);
        Rule stricter = companyRule(200L, "D-5-11", 51L, "众冠", AREA_3000_GT_NON_PUBLIC);
        Rule rent = publicRule(101L, "D-1-3", 11L, RENT_50);
        List<Rule> forward = new ArrayList<>(List.of(base, stricter, rent));
        List<Rule> backward = new ArrayList<>(List.of(rent, stricter, base));

        List<OverlayUnit> a = planner.plan(forward, clauses, policies);
        List<OverlayUnit> b = planner.plan(backward, clauses, policies);

        assertEquals(a.stream().map(u -> u.executionRule().getCode()).toList(),
                b.stream().map(u -> u.executionRule().getCode()).toList());
        assertEquals(a.size(), b.size());
    }
}
