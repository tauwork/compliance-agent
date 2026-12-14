package com.pcmvp.audit.review;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DecisionViewCatalog;
import com.pcmvp.rule.service.DroolsEvalService;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * decisionView 装配（不连库）：目录 + 固定 fact/hits，覆盖实施方案第十节场景 1-8 中
 * 装配器相关部分。hits 与 opinion 不被装配器改动（回归）。
 */
class DecisionViewAssemblerTest {

    private final DecisionViewCatalog catalog = new DecisionViewCatalog("classpath:lease-decision-view.yml");
    private final DecisionViewAssembler assembler =
            new DecisionViewAssembler(null, null, new DroolsEvalService(null, null), catalog);

    private static Rule rule(long id, String code, String name, String severity,
                             String point, String role, String clauseRef, String dsl) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setName(name);
        r.setSeverity(severity);
        r.setDecisionPoint(point);
        r.setDecisionRole(role);
        r.setClauseRef(clauseRef);
        r.setDsl(dsl == null ? "[]" : dsl);
        return r;
    }

    private Map<String, Object> build(Map<String, Object> fact, List<Rule> rules, List<RuleHit> hits) {
        Map<Long, Long> policyOf = new HashMap<>();
        for (Rule r : rules) {
            policyOf.put(r.getId(), r.getId() % 2 == 0 ? 2L : 3L);
        }
        AuditVerdict v = new AuditVerdict("YELLOW", "[]", hits, "{}", List.of(), List.of(), List.of(2L, 3L));
        return assembler.build(fact, v, hits, rules, policyOf);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> point(Map<String, Object> view, String code) {
        return (Map<String, Object>) ((List<Map<String, Object>>) view.get("points")).stream()
                .filter(p -> code.equals(p.get("code"))).findFirst().orElseThrow();
    }

    @Test
    void scenario1CollectiveAboveThresholdOffPlatform() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("subject_type", "COLLECTIVE_ENTERPRISE");
        fact.put("platform_type", "NONE");
        Rule d21 = rule(1, "D-2-1", "区属门槛", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        Rule d31 = rule(2, "D-3-1", "集体门槛", "黄", "PATH_GATE", "THRESHOLD", "细则第二条", null);
        Rule d41 = rule(3, "D-4-1", "禁止标的", "红", "ADMISSION", null, "办法第五条", null);
        List<RuleHit> hits = List.of(new RuleHit("D-3-1", "集体门槛", "黄", 0));
        Map<String, Object> view = build(fact, List.of(d41, d21, d31), hits);
        assertEquals("COLLECTIVE", view.get("subject"));
        assertEquals("PLATFORM_REQUIRED", view.get("path"));
        Map<String, Object> pathGate = point(view, "PATH_GATE");
        assertEquals("HIT", pathGate.get("status"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) pathGate.get("rules");
        assertEquals(List.of("D-2-1", "D-3-1"), rows.stream().map(r -> r.get("code")).toList());
        assertTrue(rows.stream().anyMatch(r -> Long.valueOf(2L).equals(r.get("policyId"))));
        // 18 点全在数组、顺序固定
        assertEquals(18, ((List<?>) view.get("points")).size());
        assertEquals("ADMISSION", ((List<Map<String, Object>>) view.get("points")).get(0).get("code"));
    }

    @Test
    void scenario2GovUnitNoSchemePublicityRule() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("subject_type", "GOV_UNIT");
        Rule d46 = rule(1, "D-4-6", "门槛上平台", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        Map<String, Object> view = build(fact, List.of(d46), List.of());
        assertEquals("GOV_UNIT", view.get("subject"));
        assertEquals("NO_RULE", point(view, "SCHEME_PUBLICITY").get("status"));
        assertTrue(((List<?>) point(view, "SCHEME_PUBLICITY").get("rules")).isEmpty());
        List<Map<String, Object>> pathGateRules = (List<Map<String, Object>>) point(view, "PATH_GATE").get("rules");
        assertEquals(List.of("D-4-6"), pathGateRules.stream().map(r -> r.get("code")).toList());
    }

    @Test
    void scenario3SpecialSubjectThirdPartyPlatform() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("subject_type", "GOV_UNIT");
        fact.put("platform_type", "THIRD_PARTY");
        Rule d422 = rule(1, "D-4-22", "特殊主体上平台", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        List<RuleHit> hits = List.of(new RuleHit("D-4-22", "特殊主体上平台", "黄", 0));
        Map<String, Object> view = build(fact, List.of(d422), hits);
        Map<String, Object> pathGate = point(view, "PATH_GATE");
        assertEquals("HIT", pathGate.get("status"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) pathGate.get("rules");
        assertEquals(List.of("D-4-22"), rows.stream().map(r -> r.get("code")).toList());
    }

    @Test
    void scenario4AgreementPathPlatformNoticeNotApplicable() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("platform_type", "NONE");
        Rule d218 = rule(1, "D-2-18", "公告满期", "黄", "PLATFORM_NOTICE", null, "办法第十五条", null);
        Map<String, Object> view = build(fact, List.of(d218), List.of());
        assertEquals("OFF_PLATFORM_AGREEMENT", view.get("path"));
        Map<String, Object> platformNotice = point(view, "PLATFORM_NOTICE");
        assertEquals("NOT_APPLICABLE", platformNotice.get("status"));
        assertEquals("path", platformNotice.get("reason"));
        assertTrue(((List<?>) view.get("points")).size() == 18);
    }

    @Test
    void scenario5IdleAndCompanySystemByDocumentType() {
        Map<String, Object> fact = new HashMap<>();
        Rule idleRule = rule(1, "D-4-24", "闲置盘活", "黄", "IDLE", null, "办法第二十条", null);
        Map<String, Object> view = build(fact, List.of(idleRule), List.of());
        assertEquals("NOT_APPLICABLE", point(view, "IDLE").get("status"));
        assertEquals("document_type", point(view, "IDLE").get("reason"));
        assertEquals("NOT_APPLICABLE", point(view, "COMPANY_SYSTEM").get("status"));
        Map<String, Object> factLedger = new HashMap<>();
        factLedger.put("document_type", "asset_ledger");
        Map<String, Object> viewLedger = build(factLedger, List.of(idleRule), List.of());
        assertEquals("PASS", point(viewLedger, "IDLE").get("status"));
    }

    @Test
    void scenario6AppraisalGateAndMissingFields() {
        Map<String, Object> notAppraisal = new HashMap<>();
        notAppraisal.put("bid_base_type", "FIXED");
        Rule d213 = rule(1, "D-2-13", "评估作价", "黄", "APPRAISAL", null, "办法第十三条",
                "[{\"field\":\"appraisal_filing_no\",\"op\":\"eq\",\"value\":\"有\"}]");
        Map<String, Object> view = build(notAppraisal, List.of(d213), List.of());
        assertEquals("NOT_APPLICABLE", point(view, "APPRAISAL").get("status"));
        assertEquals("bid_base_type", point(view, "APPRAISAL").get("reason"));

        Map<String, Object> appraisal = new HashMap<>();
        appraisal.put("bid_base_type", "APPRAISAL");
        Map<String, Object> viewMissing = build(appraisal, List.of(d213), List.of());
        Map<String, Object> point = point(viewMissing, "APPRAISAL");
        assertEquals("UNDETERMINED", point.get("status"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) point.get("rules");
        assertEquals(List.of("appraisal_filing_no"), rows.get(0).get("missing"));
        assertFalse((Boolean) rows.get(0).get("hit"));
    }

    @Test
    void scenario7CollectionNoRuleIsNotPass() {
        Map<String, Object> fact = new HashMap<>();
        Rule d46 = rule(1, "D-4-6", "门槛上平台", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        Map<String, Object> view = build(fact, List.of(d46), List.of());
        assertEquals("NO_RULE", point(view, "COLLECTION").get("status"));
        assertEquals("NO_RULE", point(view, "PERFORMANCE").get("status"));
    }

    @Test
    void scenario8UnknownSubjectAndPathKeepsPointsIntact() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("subject_type", "WHOEVER");
        Rule d218 = rule(1, "D-2-18", "公告满期", "黄", "PLATFORM_NOTICE", null, "办法第十五条", null);
        Map<String, Object> view = build(fact, List.of(d218), List.of());
        assertEquals("UNKNOWN", view.get("subject"));
        assertEquals("UNKNOWN", view.get("path"));
        // 全不匹配路径 → PLATFORM_NOTICE 无可用路径匹配 → 仍不适用（reason path）
        assertEquals("NOT_APPLICABLE", point(view, "PLATFORM_NOTICE").get("status"));
    }

    @Test
    void regressionHitsListUntouched() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("platform_type", "NONE");
        Rule d31 = rule(1, "D-3-1", "集体门槛", "黄", "PATH_GATE", "THRESHOLD", "细则第二条", null);
        List<RuleHit> hits = List.of(new RuleHit("D-3-1", "集体门槛", "黄", 0));
        build(fact, List.of(d31), hits);
        assertEquals(1, hits.size());
        assertEquals("D-3-1", hits.get(0).getCode());
        assertEquals("黄", hits.get(0).getSeverity());
    }
}
