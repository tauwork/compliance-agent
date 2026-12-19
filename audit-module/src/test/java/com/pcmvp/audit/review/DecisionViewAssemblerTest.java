package com.pcmvp.audit.review;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.RuleHit;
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
 * decisionView 装配（不连库）：扁平命中列表与待人工核查；不再按判定点分组。
 * 在场政策为名称列表 + 企业制度命中证据（applicableSystems / policies.evidence）。
 */
class DecisionViewAssemblerTest {

    private final DroolsEvalService eval = new DroolsEvalService(null, null);
    private final DecisionViewAssembler assembler =
            new DecisionViewAssembler(null, null, eval, new RuleHitEvidence(eval));

    private static Rule rule(long id, String code, String name, boolean reviewRequired,
                             String clauseRef, String dsl) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setName(name);
        r.setReviewRequired(reviewRequired);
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
    private static List<Map<String, Object>> hitRules(Map<String, Object> view) {
        return (List<Map<String, Object>>) view.get("hitRules");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> advisories(Map<String, Object> view) {
        return (List<Map<String, Object>>) view.get("advisories");
    }

    @Test
    void hitRuleNeedsNoDecisionPointAndShowsPolicy() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("platform_type", "NONE");
        Rule d31 = rule(2, "D-3-1", "集体门槛", true, "细则第二条", null);
        Rule d41 = rule(3, "D-4-1", "禁止标的", false, "办法第五条", null);
        List<RuleHit> hits = List.of(new RuleHit("D-3-1", "集体门槛", "黄", 0));
        Map<String, Object> view = build(fact, List.of(d41, d31), hits);
        assertFalse(view.containsKey("subject"));
        assertFalse(view.containsKey("points"));
        assertFalse(view.containsKey("path"));
        List<Map<String, Object>> rows = hitRules(view);
        assertEquals(List.of("D-3-1"), rows.stream().map(r -> r.get("code")).toList());
        assertEquals(Boolean.TRUE, rows.get(0).get("hit"));
        // id=2 → policyId 2（偶数位规则映射到政策 2）
        assertEquals(Long.valueOf(2L), rows.get(0).get("policyId"));
        assertEquals("细则第二条", rows.get(0).get("clauseRef"));
        assertEquals("UNVERIFIABLE", rows.get(0).get("reason"));
        assertTrue(String.valueOf(rows.get(0).get("checkHint")).contains("集体门槛"));
        List<Map<String, Object>> advs = advisories(view);
        assertEquals(List.of("D-3-1"), advs.stream().map(r -> r.get("code")).toList());
        assertEquals("UNVERIFIABLE", advs.get(0).get("reason"));
        assertTrue(String.valueOf(advs.get(0).get("checkHint")).contains("集体门槛"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> unhit = (List<Map<String, Object>>) view.get("unhitRules");
        assertEquals(List.of("D-4-1"), unhit.stream().map(r -> r.get("code")).toList());
    }

    @Test
    void missingFieldProducesAdvisoryWithDefaultHint() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("bid_base_type", "APPRAISAL");
        Rule d213 = rule(1, "D-2-13", "评估作价", true, "办法第十三条",
                "[{\"field\":\"appraisal_filing_no\",\"op\":\"eq\",\"value\":\"有\"}]");
        Map<String, Object> view = build(fact, List.of(d213), List.of());
        assertTrue(hitRules(view).isEmpty());
        List<Map<String, Object>> advs = advisories(view);
        assertEquals(1, advs.size());
        assertEquals("D-2-13", advs.get(0).get("code"));
        assertEquals(List.of("appraisal_filing_no"), advs.get(0).get("missing"));
        assertEquals("MISSING_FACT", advs.get(0).get("reason"));
        String hint = String.valueOf(advs.get(0).get("checkHint"));
        assertTrue(hint.contains("评估报告备案号"));
        assertTrue(hint.contains("评估作价"));
        assertTrue(hint.contains("请核实并补充上述字段后重新判定"));
    }

    @Test
    void advisoryPrefersRuleOwnCheckHint() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("is_renewal", true);
        Rule r = rule(1, "D-2-40", "续租评估报告无法核实", true, "第二十二条",
                "[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                        + "{\"field\":\"third_party_assessment_status\",\"op\":\"eq\",\"value\":\"UNVERIFIABLE\"}]");
        AuditVerdict v = new AuditVerdict("YELLOW", "[]", List.of(), "{}", List.of(), List.of(),
                List.of(2L), List.of());
        Map<String, Object> view = assembler.build(fact, v, List.of(), List.of(r), Map.of(1L, 2L),
                Map.of(1L, "续租评估报告已提供，但无法自动判断，请审核员人工审核。"));
        List<Map<String, Object>> advs = advisories(view);
        assertEquals(1, advs.size());
        assertEquals("续租评估报告已提供，但无法自动判断，请审核员人工审核。", advs.get(0).get("checkHint"));
    }

    @Test
    void hitRuleCarriesEvidenceAndOwnCheckHint() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_method", "NON_PUBLIC");
        fact.put("lease_area_sqm", 4500);
        Rule hitRule = rule(1, "D-2-1", "大面积非公开", true, "细则第五条",
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        Rule notHitRule = rule(2, "D-2-3", "底价未公开", true, "细则第五条",
                "[{\"field\":\"monthly_rent\",\"op\":\"gte\",\"value\":50}]");
        List<RuleHit> hits = List.of(new RuleHit("D-2-1", "大面积非公开", "黄", 0));
        AuditVerdict v = new AuditVerdict("YELLOW", "[]", hits, "{}", List.of(), List.of(),
                List.of(2L, 3L), List.of());
        Map<Long, Long> policyOf = Map.of(1L, 3L, 2L, 2L);
        Map<String, Object> view = assembler.build(fact, v, hits, List.of(hitRule, notHitRule),
                policyOf, Map.of(1L, "命中后请人工核查例外情形。"));
        List<Map<String, Object>> rows = hitRules(view);
        assertEquals(List.of("D-2-1"), rows.stream().map(r -> r.get("code")).toList());
        Map<String, Object> hitRow = rows.get(0);
        assertEquals("命中后请人工核查例外情形。", hitRow.get("checkHint"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) hitRow.get("evidence");
        assertEquals(2, evidence.size());
        assertEquals("面积（㎡）", evidence.get(0).get("label"));
        assertEquals("大于等于", evidence.get(0).get("opLabel"));
        assertEquals("3000", evidence.get(0).get("expected"));
        assertEquals("4500", evidence.get(0).get("actual"));
        assertEquals(Boolean.TRUE, evidence.get(0).get("pass"));
        assertEquals("是否公开招租", evidence.get(1).get("label"));
        assertEquals("NON_PUBLIC（非公开）", evidence.get(1).get("expected"));
        List<Map<String, Object>> advs = advisories(view);
        assertEquals(List.of("D-2-3", "D-2-1"), advs.stream().map(a -> a.get("code")).toList());
        assertEquals("MISSING_FACT", advs.get(0).get("reason"));
        assertTrue(String.valueOf(advs.get(0).get("checkHint")).contains("租金（万元/月）"));
        assertEquals("EXCEPTION", advs.get(1).get("reason"));
        assertEquals("命中后请人工核查例外情形。", advs.get(1).get("checkHint"));
        assertEquals(Boolean.TRUE, advs.get(1).get("hit"));
        // 事实缺值：未命中行不产生 evidence，也不进命中列表
        Map<String, Object> emptyView = build(new HashMap<>(), List.of(hitRule), List.of());
        assertTrue(hitRules(emptyView).isEmpty());
    }

    @Test
    void applicableSystemsCarryInstitutionEvidence() {
        Map<String, Object> fact = new HashMap<>();
        Rule d46 = rule(1, "D-4-6", "门槛上平台", true, "办法第十一条", null);
        List<Map<String, Object>> institutionHits =
                List.of(hit(2L, "云溪股份有限公司物业租赁管理制度", "海城市云溪股份有限公司", "LESSOR"));
        Map<String, Object> view = build(fact, List.of(d46), List.of(), institutionHits);
        assertEquals(institutionHits, view.get("applicableSystems"));
        // 在场政策为行列表，命中企业制度的条目带证据
        @SuppressWarnings("unchecked")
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
        Rule d46 = rule(1, "D-4-6", "门槛上平台", true, "办法第十一条", null);
        Map<String, Object> view = build(fact, List.of(d46), List.of());
        assertTrue(((List<?>) view.get("applicableSystems")).isEmpty());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) view.get("policies");
        assertTrue(rows.stream().allMatch(r -> ((List<?>) r.get("evidence")).isEmpty()));
    }

    @Test
    void regressionHitsListUntouched() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("platform_type", "NONE");
        Rule d31 = rule(1, "D-3-1", "集体门槛", true, "细则第二条", null);
        List<RuleHit> hits = List.of(new RuleHit("D-3-1", "集体门槛", "黄", 0));
        build(fact, List.of(d31), hits);
        assertEquals(1, hits.size());
        assertEquals("D-3-1", hits.get(0).getCode());
        assertEquals("黄", hits.get(0).getSeverity());
    }

    @Test
    @SuppressWarnings("unchecked")
    void suppressedContentRuleFallsIntoUnhitNotAdvisory() {
        Map<String, Object> fact = new HashMap<>();
        Rule submitted = rule(1, "D-1-4", "应编制招租方案", false, "第七条",
                "[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"招租方案\"}]");
        Rule stated = rule(2, "D-3-6", "招租方案应载明交易条件", false, "第七条",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\","
                        + "\"content\":\"交易条件\"}]");
        List<RuleHit> hits = List.of(new RuleHit("D-1-4", "应编制招租方案", "红", 0));
        AuditVerdict v = new AuditVerdict("RED", "[]", hits, "{}", List.of(), List.of(),
                List.of(2L, 3L), List.of());
        Map<String, Object> view = assembler.build(fact, v, hits, List.of(submitted, stated),
                Map.of(1L, 2L, 2L, 3L), Map.of());
        assertEquals(List.of("D-1-4"), hitRules(view).stream().map(r -> r.get("code")).toList());
        assertTrue(advisories(view).stream().noneMatch(a -> "D-3-6".equals(a.get("code"))));
        List<Map<String, Object>> unhit = (List<Map<String, Object>>) view.get("unhitRules");
        assertEquals(List.of("D-3-6"), unhit.stream().map(r -> r.get("code")).toList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void statedOnlyMaterialMissingKeepsOnlyRepresentativeInHitRules() {
        Map<String, Object> fact = new HashMap<>();
        Rule d52 = rule(2, "D-5-2", "租赁方案应载明可行性", false, "二、",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"可行性\"}]");
        Rule d51 = rule(1, "D-5-1", "租赁方案应载明租赁基本情况", false, "二、",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"物业租赁方案\","
                        + "\"content\":\"租赁基本情况\"}]");
        List<RuleHit> hits = List.of(new RuleHit("D-5-1", "租赁方案应载明租赁基本情况", "红", 0));
        AuditVerdict v = new AuditVerdict("RED", "[]", hits, "{}", List.of(), List.of(),
                List.of(3L), List.of());
        Map<String, Object> view = assembler.build(fact, v, hits, List.of(d52, d51),
                Map.of(1L, 3L, 2L, 3L), Map.of());
        assertEquals(List.of("D-5-1"), hitRules(view).stream().map(r -> r.get("code")).toList());
        List<Map<String, Object>> unhit = (List<Map<String, Object>>) view.get("unhitRules");
        assertEquals(List.of("D-5-2"), unhit.stream().map(r -> r.get("code")).toList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void hitViolationCarriesContractQuoteAndBusinessReason() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_term_months", 252);
        Rule r = rule(1, "D-5-7", "租赁期限不得超过10年", false, "第九条",
                "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]");
        List<RuleHit> hits = List.of(new RuleHit("D-5-7", r.getName(), "红", 0));
        AuditVerdict v = new AuditVerdict("RED", "[]", hits, "{}", List.of(), List.of(),
                List.of(3L), List.of());
        Map<String, Object> view = assembler.build(fact, v, hits, List.of(r), Map.of(1L, 3L), Map.of(),
                Map.of("lease_term_months", "该房屋租赁期自2026年11月16日至2047年11月17日"));
        Map<String, Object> violation = (Map<String, Object>) hitRules(view).get(0).get("violation");
        assertEquals(List.of("该房屋租赁期自2026年11月16日至2047年11月17日"), violation.get("contractQuotes"));
        String reason = String.valueOf(violation.get("reason"));
        assertTrue(reason.contains("租赁期限不得超过10年"));
        assertTrue(reason.contains("租期（月）为「252」"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void hitViolationWithoutContractQuoteFallsBackToBusinessReason() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("third_party_assessment_status", "NOT_PROVIDED");
        Rule r = rule(1, "D-1-12", "集体企业招租底价未经具备资质的第三方机构评估确定", true, "第八条",
                "[{\"field\":\"third_party_assessment_status\",\"op\":\"eq\",\"value\":\"NOT_PROVIDED\"}]");
        List<RuleHit> hits = List.of(new RuleHit("D-1-12", r.getName(), "黄", 0));
        AuditVerdict v = new AuditVerdict("YELLOW", "[]", hits, "{}", List.of(), List.of(),
                List.of(3L), List.of());
        Map<String, Object> view = assembler.build(fact, v, hits, List.of(r), Map.of(1L, 3L), Map.of());
        Map<String, Object> hitViolation = (Map<String, Object>) hitRules(view).get(0).get("violation");
        assertTrue(((List<?>) hitViolation.get("contractQuotes")).isEmpty());
        String reason = String.valueOf(hitViolation.get("reason"));
        assertTrue(reason.contains("第三方评估报告状态为「未提供」"));
        Map<String, Object> advViolation = (Map<String, Object>) advisories(view).get(0).get("violation");
        assertEquals(reason, advViolation.get("reason"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void materialStatedViolationUsesContractContentQuote() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("material_content:租赁合同:承租人不得实施虚增面积", false);
        Rule r = rule(1, "D-1-36", "租赁合同未明确禁止虚增面积", true, "第八条",
                "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\","
                        + "\"content\":\"承租人不得实施虚增面积\"}]");
        List<RuleHit> hits = List.of(new RuleHit("D-1-36", r.getName(), "黄", 0));
        AuditVerdict v = new AuditVerdict("YELLOW", "[]", hits, "{}", List.of(), List.of(),
                List.of(3L), List.of());
        Map<String, Object> view = assembler.build(fact, v, hits, List.of(r), Map.of(1L, 3L), Map.of(),
                Map.of("租赁合同｜承租人不得实施虚增面积", "已读到合同全文，未见该禁止性条款"));
        Map<String, Object> violation = (Map<String, Object>) hitRules(view).get(0).get("violation");
        assertEquals(List.of("已读到合同全文，未见该禁止性条款"), violation.get("contractQuotes"));
        assertTrue(String.valueOf(violation.get("reason")).contains("材料「租赁合同」未写明「承租人不得实施虚增面积」"));
    }

    @Test
    void redHitHasNoHintAndYellowHitKeepsHint() {
        Map<String, Object> fact = new HashMap<>();
        fact.put("lease_term_months", 300);
        fact.put("lease_area_sqm", 10);
        Rule red = rule(1, "D-R", "超上限", false, "第九条",
                "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":240}]");
        Rule green = rule(2, "D-G", "面积不足", false, "第五条",
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":1000}]");
        List<RuleHit> hits = List.of(new RuleHit("D-R", "超上限", "红", 0));
        AuditVerdict v = new AuditVerdict("RED", "[]", hits, "{}", List.of(), List.of(),
                List.of(3L), List.of());
        Map<String, Object> view = assembler.build(fact, v, hits, List.of(red, green),
                Map.of(1L, 3L, 2L, 2L), Map.of(1L, "不该出现在红灯上"));
        Map<String, Object> hitRow = hitRules(view).get(0);
        assertEquals("红", hitRow.get("severity"));
        assertFalse(hitRow.containsKey("checkHint"));
        assertTrue(advisories(view).isEmpty());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> unhit = (List<Map<String, Object>>) view.get("unhitRules");
        assertEquals(List.of("D-G"), unhit.stream().map(r -> r.get("code")).toList());
        assertEquals(false, unhit.get(0).get("reviewRequired"));
        assertFalse(unhit.get(0).containsKey("severity"));
    }
}
