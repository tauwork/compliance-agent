package com.pcmvp.audit.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.overlay.OverlayUnit;
import com.pcmvp.policy.overlay.RuleOverlayPlanner;
import com.pcmvp.policy.structure.semantic.LeaseRuleScope;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleVersionMapper;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DroolsEvalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 租赁分层叠加判定：每个执行单元只出一条结论，公共基线只做展示。 */
class AuditEngineOverlayTest {

    private static final String AREA_5000_GE =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_3000_GT =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_3000_GE =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_5000_GT =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String RENT_50 =
            "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String USE_AREA =
            "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"商业\",\"住宅\"]},"
                    + "{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";

    private static Rule rule(long id, String code, long clauseId, String tier, String owner,
                             String dsl, boolean reviewRequired) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setName(code + " 规则");
        r.setClauseId(clauseId);
        r.setScenario("lease");
        r.setLeaseSegment("COLLECTIVE");
        r.setTier(tier);
        r.setOwnerCompanyKey(owner);
        r.setDsl(dsl);
        r.setReviewRequired(reviewRequired);
        r.setClauseRef("第五条");
        r.setStatus("published");
        r.setEnabled(true);
        return r;
    }

    private static Clause clause(long id, long policyId) {
        Clause c = new Clause();
        c.setId(id);
        c.setPolicyId(policyId);
        c.setTitle("集体资产对外招租");
        c.setContent("正文");
        return c;
    }

    private static Policy policy(long id, String owner) {
        Policy p = new Policy();
        p.setId(id);
        p.setTitle("政策" + id);
        p.setOwnerCompanyKey(owner);
        return p;
    }

    private static Map<Long, Clause> clauses() {
        Map<Long, Clause> map = new LinkedHashMap<>();
        map.put(11L, clause(11L, 1L));
        map.put(51L, clause(51L, 5L));
        return map;
    }

    private static Map<Long, Policy> policies() {
        Map<Long, Policy> map = new LinkedHashMap<>();
        map.put(1L, policy(1L, null));
        map.put(5L, policy(5L, "众冠"));
        return map;
    }

    private record Fixture(AuditEngine engine, LeaseRuleScope scope, RuleMapper ruleMapper) {
    }

    private Fixture fixture(List<Rule> rules, List<OverlayUnit> units) {
        RuleMapper ruleMapper = mock(RuleMapper.class);
        when(ruleMapper.selectList(any())).thenReturn(rules);
        when(ruleMapper.selectList(isNull())).thenReturn(rules);
        RuleVersionMapper versionMapper = mock(RuleVersionMapper.class);
        DroolsEvalService eval = new DroolsEvalService(ruleMapper, versionMapper);
        OpinionComposer composer = new OpinionComposer(ruleMapper, mock(ClauseMapper.class),
                mock(PolicyMapper.class));
        @SuppressWarnings("unchecked")
        ObjectProvider<ReviewScopeResolver> scopes = mock(ObjectProvider.class);
        when(scopes.getIfAvailable()).thenReturn(null);
        LeaseRuleScope scope = mock(LeaseRuleScope.class);
        LeaseRuleScope.Decision decision = new LeaseRuleScope.Decision(rules, List.of(1L, 5L),
                List.of(), units);
        when(scope.apply(anyList(), any(), any())).thenReturn(decision);
        return new Fixture(new AuditEngine(eval, composer, scopes, scope), scope, ruleMapper);
    }

    private static JsonNode opinion(AuditVerdict verdict) throws Exception {
        return new ObjectMapper().readTree(verdict.hitsJson());
    }

    private static Map<String, Object> fact(int area) {
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("lease_area_sqm", area);
        fact.put("lease_method", "NON_PUBLIC");
        return fact;
    }

    private AuditEngine guardingEngine(List<Rule> rules) {
        RuleMapper ruleMapper = mock(RuleMapper.class);
        when(ruleMapper.selectList(any())).thenReturn(rules);
        when(ruleMapper.selectList(isNull())).thenReturn(rules);
        DroolsEvalService eval = new DroolsEvalService(ruleMapper, mock(RuleVersionMapper.class));
        OpinionComposer composer = new OpinionComposer(ruleMapper, mock(ClauseMapper.class),
                mock(PolicyMapper.class));
        @SuppressWarnings("unchecked")
        ObjectProvider<ReviewScopeResolver> scopes = mock(ObjectProvider.class);
        when(scopes.getIfAvailable()).thenReturn(null);
        LeaseRuleScope scope = mock(LeaseRuleScope.class);
        when(scope.apply(anyList(), any(), any())).thenAnswer(inv -> {
            List<Rule> kept = inv.getArgument(0);
            return new LeaseRuleScope.Decision(kept, List.of(1L), List.of(), List.of());
        });
        return new AuditEngine(eval, composer, scopes, scope);
    }

    @Test
    void materialMissingLightsOnlyMissingRuleNotItsContentChildren() {
        Rule submitted = rule(310L, "D-1-4", 11L, "PUBLIC", null,
                "[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"招租方案\"}]", false);
        Rule stated = rule(311L, "D-3-6", 11L, "PUBLIC", null,
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\","
                        + "\"content\":\"交易条件\"}]", false);
        Rule statedOnlyMaterial = rule(312L, "D-3-27", 11L, "PUBLIC", null,
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"交易方案\","
                        + "\"content\":\"交易方式\"}]", false);
        AuditEngine engine = guardingEngine(List.of(submitted, stated, statedOnlyMaterial));

        AuditVerdict document = engine.judgeText("lease", new LinkedHashMap<>(), ReviewScope.legacy("lease"),
                List.of(), "COLLECTIVE");
        assertEquals(List.of("D-1-4", "D-3-27"),
                document.hits().stream().map(RuleHit::getCode).toList());
        AuditVerdict form = engine.judgeForm("lease", new LinkedHashMap<>(), "COLLECTIVE");
        assertEquals(List.of("D-1-4", "D-3-27"),
                form.hits().stream().map(RuleHit::getCode).toList());
    }

    @Test
    void statedOnlyMaterialMissingLightsOnlyRepresentativeRule() {
        Rule d52 = rule(322L, "D-5-2", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"可行性\"}]", false);
        Rule d51 = rule(321L, "D-5-1", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"租赁基本情况\"}]", false);
        Rule d514 = rule(334L, "D-5-14", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"续约审核内容\","
                        + "\"content\":\"履约情况\"}]", false);
        Rule d513 = rule(333L, "D-5-13", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"续约审核内容\","
                        + "\"content\":\"财产概况\"}]", false);
        AuditEngine engine = guardingEngine(List.of(d52, d51, d514, d513));

        AuditVerdict document = engine.judgeText("lease", new LinkedHashMap<>(), ReviewScope.legacy("lease"),
                List.of(), "COLLECTIVE");
        assertEquals(List.of("D-5-1", "D-5-13"),
                document.hits().stream().map(RuleHit::getCode).toList());
        AuditVerdict form = engine.judgeForm("lease", new LinkedHashMap<>(), "COLLECTIVE");
        assertEquals(List.of("D-5-1", "D-5-13"),
                form.hits().stream().map(RuleHit::getCode).toList());
    }

    @Test
    void statedOnlyMaterialFoundEvaluatesAllContentRules() {
        Rule d51 = rule(321L, "D-5-1", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"租赁基本情况\"}]", false);
        Rule d52 = rule(322L, "D-5-2", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"可行性\"}]", false);
        AuditEngine engine = guardingEngine(List.of(d51, d52));
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("material:物业租赁方案", true);
        fact.put("material_content:物业租赁方案:租赁基本情况", false);
        fact.put("material_content:物业租赁方案:可行性", false);

        AuditVerdict verdict = engine.judgeForm("lease", fact, "COLLECTIVE");
        assertEquals(List.of("D-5-1", "D-5-2"),
                verdict.hits().stream().map(RuleHit::getCode).toList());
    }

    @Test
    void statedOnlyMaterialMissingInOverlayPathLightsOnlyRepresentativeRule() {
        Rule d51 = rule(321L, "D-5-1", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"租赁基本情况\"}]", false);
        Rule d52 = rule(322L, "D-5-2", 51L, "COMPANY", "众冠",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"可行性\"}]", false);
        List<OverlayUnit> units = new RuleOverlayPlanner().plan(List.of(d51, d52), clauses(), policies());
        Fixture f = fixture(List.of(d51, d52), units);

        AuditVerdict verdict = f.engine().judgeForm("lease", new LinkedHashMap<>(), "COLLECTIVE");
        assertEquals(List.of("D-5-1"), verdict.hits().stream().map(RuleHit::getCode).toList());
        assertTrue(verdict.gaps().isEmpty());
    }

    @Test
    void materialSubmittedLightsOnlyUnmetContentRule() {
        Rule submitted = rule(310L, "D-1-4", 11L, "PUBLIC", null,
                "[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"招租方案\"}]", false);
        Rule stated = rule(311L, "D-3-6", 11L, "PUBLIC", null,
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\","
                        + "\"content\":\"交易条件\"}]", false);
        AuditEngine engine = guardingEngine(List.of(submitted, stated));
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("material:招租方案", true);
        fact.put("material_content:招租方案:交易条件", false);

        AuditVerdict unmet = engine.judgeText("lease", fact, ReviewScope.legacy("lease"),
                List.of(), "COLLECTIVE");
        assertEquals(List.of("D-3-6"), unmet.hits().stream().map(RuleHit::getCode).toList());

        fact.put("material_content:招租方案:交易条件", true);
        AuditVerdict met = engine.judgeText("lease", fact, ReviewScope.legacy("lease"),
                List.of(), "COLLECTIVE");
        assertTrue(met.hits().isEmpty());
    }

    @Test
    void stricterCompanyRuleProducesSingleHitAtSixThousandSqm() throws Exception {
        Rule publicRule = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_5000_GE, true);
        Rule companyRule = rule(200L, "D-5-11", 51L, "COMPANY", "众冠", AREA_3000_GT, true);
        List<OverlayUnit> units = new RuleOverlayPlanner()
                .plan(List.of(publicRule, companyRule), clauses(), policies());
        Fixture f = fixture(List.of(publicRule, companyRule), units);

        AuditVerdict verdict = f.engine().judgeForm("lease", fact(6000), "COLLECTIVE");

        assertEquals("YELLOW", verdict.result());
        assertEquals(List.of("D-5-11"), verdict.hits().stream().map(RuleHit::getCode).toList());
        assertTrue(verdict.gaps().isEmpty());
        assertNotNull(verdict.overlay());
        assertTrue(verdict.overlay().matchedUnitCodes().contains("D-5-11"));
        assertTrue(verdict.overlay().baselineHitByExecCode().get("D-5-11"));
        JsonNode arr = opinion(verdict);
        assertEquals(1, arr.size());
        JsonNode node = arr.get(0);
        assertEquals("D-5-11", node.path("code").asText());
        assertEquals("COMPANY", node.path("tier").asText());
        assertEquals("D-1-2", node.path("baseline").path("code").asText());
        assertEquals("STRICTER", node.path("baselineRelation").asText());
        assertTrue(node.path("baselineHit").asBoolean());
        assertEquals(2, node.path("sources").size());
        assertEquals("EXECUTION", node.path("sources").get(0).path("role").asText());
        assertEquals("BASELINE", node.path("sources").get(1).path("role").asText());
    }

    @Test
    void baselineNotHitStillShownAtFourThousandSqm() throws Exception {
        Rule publicRule = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_5000_GE, true);
        Rule companyRule = rule(200L, "D-5-11", 51L, "COMPANY", "众冠", AREA_3000_GT, true);
        List<OverlayUnit> units = new RuleOverlayPlanner()
                .plan(List.of(publicRule, companyRule), clauses(), policies());
        Fixture f = fixture(List.of(publicRule, companyRule), units);

        AuditVerdict verdict = f.engine().judgeForm("lease", fact(4000), "COLLECTIVE");

        assertEquals(List.of("D-5-11"), verdict.hits().stream().map(RuleHit::getCode).toList());
        assertTrue(verdict.gaps().isEmpty());
        assertFalse(verdict.overlay().baselineHitByExecCode().get("D-5-11"));
        JsonNode node = opinion(verdict).get(0);
        assertEquals("D-1-2", node.path("baseline").path("code").asText());
        assertFalse(node.path("baselineHit").asBoolean());
        assertEquals(2, node.path("sources").size());
        assertEquals("D-1-2", node.path("sources").get(1).path("code").asText());
    }

    @Test
    void missingAreaProducesExactlyOneGapForExecutionUnit() throws Exception {
        Rule publicRule = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_5000_GE, true);
        Rule companyRule = rule(200L, "D-5-11", 51L, "COMPANY", "众冠", AREA_3000_GT, true);
        List<OverlayUnit> units = new RuleOverlayPlanner()
                .plan(List.of(publicRule, companyRule), clauses(), policies());
        Fixture f = fixture(List.of(publicRule, companyRule), units);
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("lease_method", "NON_PUBLIC");

        AuditVerdict verdict = f.engine().judgeForm("lease", fact, "COLLECTIVE");

        assertTrue(verdict.hits().isEmpty());
        assertEquals(1, verdict.gaps().size());
        assertTrue(verdict.gaps().get(0).startsWith("D-5-11 "));
        assertEquals("YELLOW", verdict.result());
        assertEquals(List.of("lease_area_sqm"),
                verdict.overlay().missingByExecCode().get("D-5-11"));
        JsonNode arr = opinion(verdict);
        assertEquals(1, arr.size());
        assertEquals("gap", arr.get(0).path("status").asText());
        assertEquals("D-5-11", arr.get(0).path("code").asText());
        assertEquals("MISSING_FACT", arr.get(0).path("reason").asText());
        assertEquals("D-1-2", arr.get(0).path("baseline").path("code").asText());
        assertFalse(arr.get(0).path("baselineHit").asBoolean());
    }

    @Test
    void companyWiderThanBaselineExecutesPublicAndMarksAnomaly() throws Exception {
        Rule publicRule = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_3000_GE, false);
        Rule wider = rule(200L, "D-5-20", 51L, "COMPANY", "众冠", AREA_5000_GT, false);
        List<OverlayUnit> units = new RuleOverlayPlanner()
                .plan(List.of(publicRule, wider), clauses(), policies());
        Fixture f = fixture(List.of(publicRule, wider), units);

        AuditVerdict verdict = f.engine().judgeForm("lease", fact(6000), "COLLECTIVE");

        assertEquals("RED", verdict.result());
        assertEquals(List.of("D-1-2"), verdict.hits().stream().map(RuleHit::getCode).toList());
        assertEquals(1, verdict.overlay().anomalies().size());
        assertEquals("D-5-20", verdict.overlay().anomalies().get(0).rule().getCode());
        JsonNode arr = opinion(verdict);
        assertEquals(1, arr.size());
        JsonNode node = arr.get(0);
        assertEquals("D-1-2", node.path("code").asText());
        assertEquals("PUBLIC", node.path("tier").asText());
        assertEquals(1, node.path("overlays").size());
        assertEquals("D-5-20", node.path("overlays").get(0).path("code").asText());
        assertEquals("WIDER_THAN_PUBLIC_BASELINE", node.path("overlays").get(0).path("anomaly").asText());

        AuditVerdict at4000 = f.engine().judgeForm("lease", fact(4000), "COLLECTIVE");
        assertEquals("RED", at4000.result());
        assertEquals(List.of("D-1-2"), at4000.hits().stream().map(RuleHit::getCode).toList());
        assertEquals(1, at4000.overlay().anomalies().size());
    }

    @Test
    void incomparableBranchesProduceTwoOpinionNodes() throws Exception {
        Rule area = rule(100L, "D-1-1", 11L, "PUBLIC", null, USE_AREA, true);
        Rule rent = rule(101L, "D-1-3", 11L, "PUBLIC", null, RENT_50, true);
        List<OverlayUnit> units = new RuleOverlayPlanner()
                .plan(List.of(area, rent), clauses(), policies());
        Fixture f = fixture(List.of(area, rent), units);
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("lease_method", "NON_PUBLIC");
        fact.put("property_use", "商业");
        fact.put("lease_area_sqm", 4000);
        fact.put("monthly_rent", 60);

        AuditVerdict verdict = f.engine().judgeForm("lease", fact, "COLLECTIVE");

        assertEquals(2, verdict.hits().size());
        JsonNode arr = opinion(verdict);
        assertEquals(2, arr.size());
        assertEquals(arr.get(0).path("obligationKey").asText(),
                arr.get(1).path("obligationKey").asText());
        assertFalse(arr.get(0).path("branchKey").asText()
                .equals(arr.get(1).path("branchKey").asText()));
    }

    @Test
    void nonLeaseScenarioKeepsLegacyPathWithoutOverlay() throws Exception {
        Rule asset = new Rule();
        asset.setId(300L);
        asset.setCode("A-1");
        asset.setName("资产规则");
        asset.setScenario("asset");
        asset.setDsl("[{\"field\":\"amount\",\"op\":\"gt\",\"value\":10}]");
        asset.setReviewRequired(false);
        asset.setStatus("published");
        asset.setEnabled(true);
        RuleMapper ruleMapper = mock(RuleMapper.class);
        when(ruleMapper.selectList(any())).thenReturn(List.of(asset));
        when(ruleMapper.selectList(isNull())).thenReturn(List.of(asset));
        DroolsEvalService eval = new DroolsEvalService(ruleMapper, mock(RuleVersionMapper.class));
        OpinionComposer composer = new OpinionComposer(ruleMapper, mock(ClauseMapper.class),
                mock(PolicyMapper.class));
        @SuppressWarnings("unchecked")
        ObjectProvider<ReviewScopeResolver> scopes = mock(ObjectProvider.class);
        when(scopes.getIfAvailable()).thenReturn(null);
        LeaseRuleScope scope = mock(LeaseRuleScope.class);
        when(scope.apply(anyList(), any(), any()))
                .thenReturn(new LeaseRuleScope.Decision(List.of(asset), List.of(3L), List.of()));
        AuditEngine engine = new AuditEngine(eval, composer, scopes, scope);
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("amount", 20);

        AuditVerdict verdict = engine.judgeForm("asset", fact, null);

        assertEquals("RED", verdict.result());
        assertNull(verdict.overlay());
        assertEquals(List.of("A-1"), verdict.hits().stream().map(RuleHit::getCode).toList());
        JsonNode arr = opinion(verdict);
        assertEquals(1, arr.size());
        assertEquals("A-1", arr.get(0).path("code").asText());
        assertFalse(arr.get(0).has("baseline"));
    }
}
