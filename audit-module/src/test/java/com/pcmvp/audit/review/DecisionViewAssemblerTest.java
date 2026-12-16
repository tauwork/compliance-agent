package com.pcmvp.audit.review;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DecisionViewCatalog;
import com.pcmvp.rule.service.DroolsEvalService;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * decisionView 装配（不连库）：目录 + 固定 fact/hits。主体展示已下线，
 * 在场政策为名称列表 + 企业制度命中证据（applicableSystems / policies.evidence）。
 */
class DecisionViewAssemblerTest {

    private final DecisionViewCatalog catalog = new DecisionViewCatalog("classpath:lease-decision-view.yml");
    private final DroolsEvalService eval = new DroolsEvalService(null, null);
    private final DecisionViewAssembler assembler =
            new DecisionViewAssembler(null, null, null, eval, catalog, new RuleHitEvidence(eval));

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

    private static Map<String, Object> hit(long policyId, String policyName, String party, String role) {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("policyId", policyId);
        h.put("policyName", policyName);
        h.put("ownerCompany", "云溪股份有限公司");
        h.put("ownerCompanyKey", "云溪");
        h.put("matchedParty", party);
        h.put("matchedPartyRole", role);
        return h;
    }

    private Map<String, Object> build(Map<String, Object> fact, List<Rule> rules, List<RuleHit> hits) {
        return build(fact, rules, hits, List.of());
    }

    private Map<String, Object> build(Map<String, Object> fact, List<Rule> rules, List<RuleHit> hits,
                                      List<Map<String, Object>> institutionHits) {
        Map<Long, Long> policyOf = new HashMap<>();
        for (Rule r : rules) {
            policyOf.put(r.getId(), r.getId() % 2 == 0 ? 2L : 3L);
        }
        AuditVerdict v = new AuditVerdict("YELLOW", "[]", hits, "{}", List.of(), List.of(),
                List.of(2L, 3L), institutionHits);
        return assembler.build(fact, v, hits, rules, policyOf, Map.of());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> point(Map<String, Object> view, String code) {
        return (Map<String, Object>) ((List<Map<String, Object>>) view.get("points")).stream()
                .filter(p -> code.equals(p.get("code"))).findFirst().orElseThrow();
    }

    @Test
    void scenario1CollectiveAboveThresholdOffPlatform() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("platform_type", "NONE");
        Rule d21 = rule(1, "D-2-1", "区属门槛", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        Rule d31 = rule(2, "D-3-1", "集体门槛", "黄", "PATH_GATE", "THRESHOLD", "细则第二条", null);
        Rule d41 = rule(3, "D-4-1", "禁止标的", "红", "ADMISSION", null, "办法第五条", null);
        List<RuleHit> hits = List.of(new RuleHit("D-3-1", "集体门槛", "黄", 0));
        Map<String, Object> view = build(fact, List.of(d41, d21, d31), hits);
        assertFalse(view.containsKey("subject"));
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
        Rule d46 = rule(1, "D-4-6", "门槛上平台", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        Map<String, Object> view = build(fact, List.of(d46), List.of());
        assertEquals("NO_RULE", point(view, "SCHEME_PUBLICITY").get("status"));
        assertTrue(((List<?>) point(view, "SCHEME_PUBLICITY").get("rules")).isEmpty());
        List<Map<String, Object>> pathGateRules = (List<Map<String, Object>>) point(view, "PATH_GATE").get("rules");
        assertEquals(List.of("D-4-6"), pathGateRules.stream().map(r -> r.get("code")).toList());
    }

    @Test
    void scenario3SpecialSubjectThirdPartyPlatform() {
        Map<String, Object> fact = new HashMap<>();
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
        // 三值判定：无确定失败且有缺失 → 黄灯待人工核查（ADVISORY）
        assertEquals("ADVISORY", point.get("status"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) point.get("rules");
        assertEquals(List.of("appraisal_filing_no"), rows.get(0).get("missing"));
        assertFalse((Boolean) rows.get(0).get("hit"));
        assertEquals(Boolean.TRUE, rows.get(0).get("advisory"));
        assertEquals("黄", rows.get(0).get("advisorySeverity"));
        assertEquals(DecisionViewAssembler.ADVISORY_DEFAULT_HINT, rows.get(0).get("checkHint"));
        List<Map<String, Object>> advisories = (List<Map<String, Object>>) viewMissing.get("advisories");
        assertEquals(1, advisories.size());
        assertEquals("D-2-13", advisories.get(0).get("code"));
        assertEquals(List.of("appraisal_filing_no"), advisories.get(0).get("missing"));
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
    void scenario8UnknownPathKeepsPointsIntact() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("platform_type", "WHOEVER");
        Rule d218 = rule(1, "D-2-18", "公告满期", "黄", "PLATFORM_NOTICE", null, "办法第十五条", null);
        Map<String, Object> view = build(fact, List.of(d218), List.of());
        assertEquals("UNKNOWN", view.get("path"));
        // 全不匹配路径 → PLATFORM_NOTICE 无可用路径匹配 → 仍不适用（reason path）
        assertEquals("NOT_APPLICABLE", point(view, "PLATFORM_NOTICE").get("status"));
    }

    @Test
    void applicableSystemsCarryInstitutionEvidence() {
        Map<String, Object> fact = new HashMap<>();
        Rule d46 = rule(1, "D-4-6", "门槛上平台", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        List<Map<String, Object>> institutionHits =
                List.of(hit(2L, "云溪股份有限公司物业租赁管理制度", "海城市云溪股份有限公司", "LESSOR"));
        Map<String, Object> view = build(fact, List.of(d46), List.of(), institutionHits);
        assertEquals(institutionHits, view.get("applicableSystems"));
        // 在场政策为行列表，命中企业制度的条目带证据
        List<Map<String, Object>> rows = (List<Map<String, Object>>) view.get("policies");
        assertEquals(List.of(2L, 3L), rows.stream().map(r -> r.get("id")).toList());
        Map<String, Object> institutionRow = rows.stream()
                .filter(r -> Long.valueOf(2L).equals(r.get("id"))).findFirst().orElseThrow();
        assertEquals(1, ((List<?>) institutionRow.get("evidence")).size());
        Map<String, Object> publicRow = rows.stream()
                .filter(r -> Long.valueOf(3L).equals(r.get("id"))).findFirst().orElseThrow();
        assertTrue(((List<?>) publicRow.get("evidence")).isEmpty());
        // 单测不连库：政策名回落为 ID 占位
        assertEquals("政策 #2", institutionRow.get("name"));
    }

    @Test
    void factWithoutPartiesShowsNoEvidence() {
        Map<String, Object> fact = new HashMap<>();
        Rule d46 = rule(1, "D-4-6", "门槛上平台", "黄", "PATH_GATE", "THRESHOLD", "办法第十一条", null);
        Map<String, Object> view = build(fact, List.of(d46), List.of());
        assertTrue(((List<?>) view.get("applicableSystems")).isEmpty());
        List<Map<String, Object>> rows = (List<Map<String, Object>>) view.get("policies");
        assertTrue(rows.stream().allMatch(r -> ((List<?>) r.get("evidence")).isEmpty()));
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

    @Test
    void advisoryPrefersRuleOwnCheckHintAndListsInAdvisories() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("is_renewal", true);
        fact.put("third_party_assessment_status", "UNVERIFIABLE");
        Rule r = rule(1, "D-2-40", "续租评估报告无法核实", "黄", "APPRAISAL", null, "第二十二条",
                "[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                        + "{\"field\":\"third_party_assessment_status\",\"op\":\"eq\",\"value\":\"UNVERIFIABLE\"}]");
        Map<String, Object> noHit = new HashMap<>(fact);
        noHit.remove("third_party_assessment_status");
        noHit.put("bid_base_type", "APPRAISAL");
        AuditVerdict v = new AuditVerdict("YELLOW", "[]", List.of(), "{}", List.of(), List.of(),
                List.of(2L), List.of());
        Map<String, Object> view = assembler.build(noHit, v, List.of(), List.of(r), Map.of(1L, 2L),
                Map.of(1L, "续租评估报告已提供，但无法自动判断，请审核员人工审核。"));
        Map<String, Object> rows = (Map<String, Object>) ((List<Map<String, Object>>)
                point(view, "APPRAISAL").get("rules")).get(0);
        assertEquals(Boolean.TRUE, rows.get("advisory"));
        assertEquals("续租评估报告已提供，但无法自动判断，请审核员人工审核。", rows.get("checkHint"));
        List<Map<String, Object>> advisories = (List<Map<String, Object>>) view.get("advisories");
        assertEquals(1, advisories.size());
        assertEquals("续租评估报告已提供，但无法自动判断，请审核员人工审核。", advisories.get(0).get("checkHint"));
    }

    @Test
    void hitRuleCarriesEvidenceWhileOthersDoNot() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_method", "NON_PUBLIC");
        fact.put("lease_area_sqm", 4500);
        Rule hitRule = rule(1, "D-2-1", "大面积非公开", "黄", "PATH_GATE", "THRESHOLD", "细则第五条",
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        Rule notHitRule = rule(2, "D-2-3", "底价未公开", "黄", "PATH_GATE", null, "细则第五条",
                "[{\"field\":\"monthly_rent\",\"op\":\"gte\",\"value\":50}]");
        List<RuleHit> hits = List.of(new RuleHit("D-2-1", "大面积非公开", "黄", 0));
        Map<String, Object> view = build(fact, List.of(hitRule, notHitRule), hits);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) point(view, "PATH_GATE").get("rules");
        Map<String, Object> hitRow = rows.stream().filter(r -> "D-2-1".equals(r.get("code"))).findFirst().orElseThrow();
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) hitRow.get("evidence");
        assertEquals(2, evidence.size());
        assertEquals("面积（㎡）", evidence.get(0).get("label"));
        assertEquals("大于等于", evidence.get(0).get("opLabel"));
        assertEquals("3000", evidence.get(0).get("expected"));
        assertEquals("4500", evidence.get(0).get("actual"));
        assertEquals(Boolean.TRUE, evidence.get(0).get("pass"));
        assertEquals("是否公开招租", evidence.get(1).get("label"));
        assertEquals("NON_PUBLIC（非公开）", evidence.get(1).get("expected"));
        assertEquals("NON_PUBLIC（非公开）", evidence.get(1).get("actual"));
        // 未命中行不带 evidence
        Map<String, Object> notHitRow = rows.stream().filter(r -> "D-2-3".equals(r.get("code"))).findFirst().orElseThrow();
        assertFalse(notHitRow.containsKey("evidence"));
        // 事实缺值：未命中行也不产生 evidence 键
        Map<String, Object> emptyView = build(new HashMap<>(), List.of(hitRule), List.of());
        Map<String, Object> emptyRow = (Map<String, Object>) ((List<Map<String, Object>>)
                point(emptyView, "PATH_GATE").get("rules")).get(0);
        assertFalse(emptyRow.containsKey("evidence"));
    }
}
