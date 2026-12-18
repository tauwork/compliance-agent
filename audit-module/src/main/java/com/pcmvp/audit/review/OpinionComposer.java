package com.pcmvp.audit.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.overlay.OverlayUnit;
import com.pcmvp.policy.overlay.SuppressedOverlay;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DroolsEvalService;
import com.pcmvp.rule.service.HitSeverity;
import com.pcmvp.rule.service.RuleMergeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 判定完成之后，用规则条件和知识库条款原文组织理由。不改变命中列表。 */
@Service
public class OpinionComposer {

    private static final Logger log = LoggerFactory.getLogger(OpinionComposer.class);
    private static final int QUOTE_LIMIT = 180;

    private static final Map<String, String> FIELD_LABEL = Map.ofEntries(
            Map.entry("disposal_mode", "处置方式"),
            Map.entry("exemption", "豁免情形"),
            Map.entry("book_value", "账面价值（万元）"),
            Map.entry("appraised_value", "评估值（万元）"),
            Map.entry("listing_price", "拟挂牌价（万元）"),
            Map.entry("deal_price", "成交价（万元）"),
            Map.entry("resolution_no", "决策决议编号"),
            Map.entry("days_since_assessment", "距评估基准日（天）"),
            Map.entry("deal_discount", "成交价/挂牌价"),
            Map.entry("assessment_date", "评估基准日"),
            Map.entry("balance_ratio", "担保余额占净资产比例"),
            Map.entry("guarantee_amount", "本次担保金额（万元）"),
            Map.entry("guaranteeee_rating", "被担保方评级"),
            Map.entry("is_holding_sub", "是否本集团控股子企业"),
            Map.entry("counter_guarantee", "是否落实反担保"),
            Map.entry("lease_term_months", "租期（月）"),
            Map.entry("monthly_rent", "租金（万元/月）"),
            Map.entry("lease_method", "是否公开招租"),
            Map.entry("lease_trade_method", "交易方式"),
            Map.entry("single_source_lawfulness", "单一来源合法性"),
            Map.entry("direct_agreement_lawfulness", "直接协议合法性"),
            Map.entry("nonpublic_reason", "非公开理由"),
            Map.entry("nonpublic_support", "非公开材料"),
            Map.entry("nonpublic_lawfulness", "非公开合法性"),
            Map.entry("entity_type", "单位类型"),
            Map.entry("appraised_rent", "评估租金（万元/月）"),
            Map.entry("extension_months", "延续执行（月）"),
            Map.entry("rent_adjust_clause", "约定年度调租"),
            Map.entry("sublease_clause", "约定不得转租"),
            Map.entry("sublease_support", "转租分租例外证明"),
            Map.entry("supervisor_approval_no", "主管部门批复"),
            Map.entry("fiscal_filing_no", "财政备案号"),
            Map.entry("investor_approval_no", "出资单位审批"),
            Map.entry("city_approval_no", "政府同意文号"),
            Map.entry("deposit_amount", "押金（万元）"),
            Map.entry("rent_arrears", "欠租（万元）"),
            Map.entry("lease_area_sqm", "面积（㎡）"),
            Map.entry("annual_rent", "年租金（万元）"),
            Map.entry("property_status", "物业状态"),
            Map.entry("funding_source", "资金来源"),
            Map.entry("coowner_consent", "共有人同意"),
            Map.entry("property_use", "物业用途"),
            Map.entry("platform_type", "交易平台"),
            Map.entry("trade_record_no", "交易编号"),
            Map.entry("bid_base_type", "底价依据"),
            Map.entry("appraisal_filing_no", "评估报告备案号"),
            Map.entry("plan_filing_no", "出租方案备案号"),
            Map.entry("bidder_count", "符合条件的意向承租人数量"),
            Map.entry("public_notice_days", "公示天数"),
            Map.entry("original_base_rent", "原招租底价（万元/月）"),
            Map.entry("price_cut_ratio", "单次降价幅度"),
            Map.entry("cumulative_price_cut", "累计降价幅度"),
            Map.entry("price_below_explanation", "低价书面说明"),
            Map.entry("decision_meeting", "研究决策会议"),
            Map.entry("sublease_occurred", "实际转租"),
            Map.entry("public_welfare_terms", "公益考核条款"),
            Map.entry("annual_filing_no", "年度备案号"),
            Map.entry("change_type", "变更类型"),
            Map.entry("reapproval_no", "变更重新审批号"),
            Map.entry("contract_end_date", "合同到期日"),
            Map.entry("days_to_expiry", "距到期天数"),
            Map.entry("internal_decision_no", "内部决策文号"),
            Map.entry("special_case_note", "特殊情况说明"),
            Map.entry("force_majeure_clause", "不可抗力/终止条款"),
            Map.entry("internal_decision_done", "内部决策履行"),
            Map.entry("ownership_proof_type", "权属证明材料"),
            Map.entry("office_affairs_opinion_no", "机关事务部门意见"),
            Map.entry("qualification_conditions", "是否设置承租资格条件"),
            Map.entry("legal_review_no", "法制机构意见"),
            Map.entry("property_coowned", "物业是否共有产权"),
            Map.entry("nonpublic_tenant_proof", "非公开-承租方主体证明"),
            Map.entry("nonpublic_intent_agreement", "非公开-意向协议"),
            Map.entry("is_renewal", "是否续租"),
            Map.entry("original_lease_area_sqm", "原租赁合同出租面积（㎡）"),
            Map.entry("original_lease_term_months", "原租赁合同出租期限（月）"),
            Map.entry("has_rent_free_clause", "本次合同是否约定免租期"),
            Map.entry("third_party_assessment_status", "第三方评估报告状态"));

    /** 算子中文文案；decisionView 命中明细（RuleHitEvidence）与本类共用同一口径。 */
    public static final Map<String, String> OP_LABEL = Map.of(
            "eq", "等于",
            "neq", "不等于",
            "gt", "大于",
            "gte", "大于等于",
            "lt", "小于",
            "lte", "小于等于",
            "in", "属于",
            "not_in", "不属于",
            "lt_field", "低于");

    private final RuleMapper rules;
    private final ClauseMapper clauses;
    private final PolicyMapper policies;
    private final ObjectMapper om = new ObjectMapper();

    public OpinionComposer(RuleMapper rules, ClauseMapper clauses, PolicyMapper policies) {
        this.rules = rules;
        this.clauses = clauses;
        this.policies = policies;
    }

    public String render(List<RuleHit> hits, Map<String, Object> fact, ReviewScope scope,
                         List<String> gaps, List<String> coverage) {
        return render(hits, fact, scope, gaps, coverage, null);
    }

    /**
     * 租赁分层叠加：以 overlay.units 为唯一聚合依据，每个执行单元一条结论；
     * 非租赁或 overlay 为空时完全走旧逻辑。
     */
    public String render(List<RuleHit> hits, Map<String, Object> fact, ReviewScope scope,
                         List<String> gaps, List<String> coverage, OverlayResult overlay) {
        if (overlay == null || overlay.units().isEmpty()) {
            return renderLegacy(hits, fact, scope, gaps, coverage);
        }
        try {
            ArrayNode arr = om.createArrayNode();
            Set<String> hitCodes = new LinkedHashSet<>();
            if (hits != null) {
                for (RuleHit hit : hits) hitCodes.add(hit.getCode());
            }
            for (OverlayUnit unit : overlay.units()) {
                Rule exec = unit.executionRule();
                if (exec == null) continue;
                boolean matched = overlay.matchedUnitCodes().contains(exec.getCode())
                        || hitCodes.contains(exec.getCode());
                if (!matched) continue;
                ObjectNode node = arr.addObject();
                String severity = HitSeverity.fromReviewRequired(exec.getReviewRequired());
                node.put("code", exec.getCode());
                node.put("name", exec.getName());
                node.put("severity", severity);
                node.put("status", "hit");
                if (exec.getMergeKey() != null && !exec.getMergeKey().isBlank()) {
                    node.put("mergeKey", exec.getMergeKey());
                }
                String tier = tierOf(exec);
                if (tier != null) node.put("tier", tier);
                String owner = ownerOf(unit);
                if (owner != null) node.put("ownerCompanyKey", owner);
                node.put("mergedCount", unit.sourceRules().size());
                node.put("obligationKey", unit.obligationKey());
                node.put("branchKey", unit.branchKey());
                Rule baseline = unit.baselineRule();
                if (baseline != null) {
                    node.set("baseline", baselineNode(baseline, scope));
                } else {
                    node.putNull("baseline");
                }
                node.put("baselineRelation", unit.baselineRelation());
                node.put("baselineHit", overlay.baselineHitByExecCode()
                        .getOrDefault(exec.getCode(), false));
                node.set("overlays", overlayNodes(unit.suppressedOverlays()));
                fillReason(node, exec, fact, scope);
                if (HitSeverity.YELLOW.equals(severity)) {
                    String hint = ruleHint(exec);
                    if (hint == null && baseline != null) hint = ruleHint(baseline);
                    if (hint == null) {
                        String name = node.path("name").asText("该规则");
                        String ref = node.path("clauseRef").asText("");
                        hint = "命中规则「" + name + "」" + (ref.isBlank() ? "" : "（依据" + ref + "）")
                                + "，请人工复核后确认是否违规。";
                    }
                    node.put("checkHint", hint);
                }
                ArrayNode sourceNodes = node.putArray("sources");
                Set<String> seen = new LinkedHashSet<>();
                for (Rule rule : unit.sourceRules()) {
                    if (rule == null || !seen.add(sourceKey(rule))) continue;
                    appendSource(sourceNodes, rule, roleOf(rule, exec, baseline), scope);
                }
                if (baseline != null && seen.add(sourceKey(baseline))) {
                    appendSource(sourceNodes, baseline, "BASELINE", scope);
                }
            }

            List<String> remainingGaps = new ArrayList<>(gaps == null ? List.of() : gaps);
            for (OverlayUnit unit : overlay.units()) {
                Rule exec = unit.executionRule();
                if (exec == null) continue;
                DroolsEvalService.Outcome outcome = overlay.outcomeByExecCode().get(exec.getCode());
                if (outcome != DroolsEvalService.Outcome.UNDETERMINED) continue;
                String gap = takeGap(remainingGaps, exec.getCode());
                if (gap == null) {
                    gap = gapText(exec, overlay.missingByExecCode().get(exec.getCode()));
                }
                ObjectNode node = arr.addObject();
                node.put("code", exec.getCode() == null ? "" : exec.getCode());
                node.put("name", gap);
                node.put("severity", "");
                node.put("status", "gap");
                node.put("clauseRef", "");
                node.put("quote", "");
                node.put("advice", gap);
                node.put("reason", "MISSING_FACT");
                node.put("checkHint", gap);
                node.put("obligationKey", unit.obligationKey());
                node.put("branchKey", unit.branchKey());
                String tier = tierOf(exec);
                if (tier != null) node.put("tier", tier);
                String owner = ownerOf(unit);
                if (owner != null) node.put("ownerCompanyKey", owner);
                if (unit.baselineRule() != null) {
                    node.set("baseline", baselineNode(unit.baselineRule(), scope));
                } else {
                    node.putNull("baseline");
                }
                node.put("baselineRelation", unit.baselineRelation());
            }
            for (String gap : remainingGaps) {
                ObjectNode node = arr.addObject();
                node.put("code", "");
                node.put("name", gap);
                node.put("severity", "");
                node.put("status", "gap");
                node.put("clauseRef", "");
                node.put("quote", "");
                node.put("advice", gap);
                node.put("reason", "MISSING_FACT");
                node.put("checkHint", gap);
            }
            for (String note : coverage) {
                ObjectNode node = arr.addObject();
                node.put("code", "");
                node.put("name", "覆盖说明");
                node.put("severity", "");
                node.put("status", "coverage");
                node.put("clauseRef", "");
                node.put("quote", "");
                node.put("advice", note);
            }
            return om.writeValueAsString(arr);
        } catch (Exception e) {
            log.warn("compose overlay opinion failed hits={}", hits == null ? 0 : hits.size(), e);
            return "[]";
        }
    }

    private String renderLegacy(List<RuleHit> hits, Map<String, Object> fact, ReviewScope scope,
                                List<String> gaps, List<String> coverage) {
        try {
            Map<String, Rule> index = new HashMap<>();
            for (Rule rule : rules.selectList(null)) {
                index.put(rule.getCode(), rule);
            }
            ArrayNode arr = om.createArrayNode();
            // 同一 mergeKey 的多条规则是同一义务的分支/来源，只输出一条命中。
            Map<String, List<RuleHit>> groups = new LinkedHashMap<>();
            for (RuleHit hit : hits) {
                Rule rule = index.get(hit.getCode());
                String key = rule != null && rule.getMergeKey() != null && !rule.getMergeKey().isBlank()
                        ? "M:" + rule.getMergeKey()
                        : "C:" + hit.getCode();
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(hit);
            }
            for (Map.Entry<String, List<RuleHit>> entry : groups.entrySet()) {
                List<RuleHit> group = entry.getValue();
                Rule representative = representative(group, index);
                RuleHit first = group.get(0);
                ObjectNode node = arr.addObject();
                String severity = representative == null
                        ? normalSeverity(first.getSeverity())
                        : com.pcmvp.rule.service.HitSeverity.fromReviewRequired(representative.getReviewRequired());
                node.put("code", representative == null ? first.getCode() : representative.getCode());
                node.put("name", representative == null ? first.getName() : representative.getName());
                node.put("severity", severity);
                node.put("status", "hit");
                if (entry.getKey().startsWith("M:")) {
                    node.put("mergeKey", entry.getKey().substring(2));
                }
                if (representative != null && representative.getTier() != null) {
                    node.put("tier", representative.getTier());
                }
                node.put("mergedCount", group.size());
                fillReason(node, representative, fact, scope);
                if (com.pcmvp.rule.service.HitSeverity.YELLOW.equals(severity)) {
                    String hint = groupCheckHint(group, index);
                    if (hint == null || hint.isBlank()) {
                        String name = node.path("name").asText("该规则");
                        String ref = node.path("clauseRef").asText("");
                        hint = "命中规则「" + name + "」" + (ref.isBlank() ? "" : "（依据" + ref + "）")
                                + "，请人工复核后确认是否违规。";
                    }
                    node.put("checkHint", hint);
                }
                ArrayNode sourceNodes = node.putArray("sources");
                Set<String> seen = new LinkedHashSet<>();
                for (RuleHit hit : group) {
                    Rule rule = index.get(hit.getCode());
                    if (rule == null || !seen.add(rule.getCode())) continue;
                    ObjectNode source = sourceNodes.addObject();
                    source.put("code", rule.getCode());
                    source.put("name", rule.getName());
                    source.put("severity", com.pcmvp.rule.service.HitSeverity.fromReviewRequired(rule.getReviewRequired()));
                    if (rule.getTier() != null) source.put("tier", rule.getTier());
                    if (rule.getCheckHint() != null && !rule.getCheckHint().isBlank()) {
                        source.put("checkHint", rule.getCheckHint());
                    }
                    Citation citation = cite(rule, scope);
                    source.put("clauseRef", citation.label);
                    source.put("quote", citation.quote);
                }
            }
            for (String gap : gaps) {
                ObjectNode node = arr.addObject();
                node.put("code", "");
                node.put("name", gap);
                node.put("severity", "");
                node.put("status", "gap");
                node.put("clauseRef", "");
                node.put("quote", "");
                node.put("advice", gap);
                node.put("reason", "MISSING_FACT");
                node.put("checkHint", gap);
            }
            for (String note : coverage) {
                ObjectNode node = arr.addObject();
                node.put("code", "");
                node.put("name", "覆盖说明");
                node.put("severity", "");
                node.put("status", "coverage");
                node.put("clauseRef", "");
                node.put("quote", "");
                node.put("advice", note);
            }
            return om.writeValueAsString(arr);
        } catch (Exception e) {
            log.warn("compose opinion failed hits={}", hits.size(), e);
            return "[]";
        }
    }

    private static String tierOf(Rule rule) {
        if (rule == null) return null;
        if (rule.getTier() != null && !rule.getTier().isBlank()) {
            return rule.getTier().trim().toUpperCase(java.util.Locale.ROOT);
        }
        return RuleMergeKey.tier(rule.getOwnerCompanyKey());
    }

    private static String ownerOf(OverlayUnit unit) {
        if (unit.ownerCompanyKey() != null && !unit.ownerCompanyKey().isBlank()) {
            return unit.ownerCompanyKey().trim();
        }
        Rule exec = unit.executionRule();
        if (exec != null && exec.getOwnerCompanyKey() != null && !exec.getOwnerCompanyKey().isBlank()) {
            return exec.getOwnerCompanyKey().trim();
        }
        return null;
    }

    private ObjectNode baselineNode(Rule baseline, ReviewScope scope) {
        ObjectNode b = om.createObjectNode();
        b.put("code", baseline.getCode());
        b.put("name", baseline.getName());
        Long policyId = policyIdOf(baseline);
        if (policyId != null) b.put("policyId", policyId);
        String tier = tierOf(baseline);
        b.put("tier", tier == null ? RuleMergeKey.PUBLIC : tier);
        Citation citation = cite(baseline, scope);
        String clauseRef = baseline.getClauseRef() == null || baseline.getClauseRef().isBlank()
                ? citation.label : baseline.getClauseRef();
        b.put("clauseRef", clauseRef == null ? "" : clauseRef);
        b.put("quote", citation.quote() == null ? "" : citation.quote());
        b.put("severity", HitSeverity.fromReviewRequired(baseline.getReviewRequired()));
        return b;
    }

    private ArrayNode overlayNodes(List<SuppressedOverlay> overlays) {
        ArrayNode arr = om.createArrayNode();
        if (overlays == null) return arr;
        for (SuppressedOverlay suppressed : overlays) {
            if (suppressed == null || suppressed.rule() == null) continue;
            Rule rule = suppressed.rule();
            ObjectNode node = arr.addObject();
            node.put("code", rule.getCode());
            node.put("name", rule.getName());
            String owner = suppressed.ownerCompanyKey() != null && !suppressed.ownerCompanyKey().isBlank()
                    ? suppressed.ownerCompanyKey().trim() : trim(rule.getOwnerCompanyKey());
            if (owner != null) node.put("ownerCompanyKey", owner);
            node.put("relation", suppressed.relation());
            node.put("anomaly", suppressed.anomaly());
        }
        return arr;
    }

    private void appendSource(ArrayNode nodes, Rule rule, String role, ReviewScope scope) {
        ObjectNode source = nodes.addObject();
        source.put("code", rule.getCode());
        source.put("name", rule.getName());
        source.put("severity", HitSeverity.fromReviewRequired(rule.getReviewRequired()));
        String tier = tierOf(rule);
        if (tier != null) source.put("tier", tier);
        source.put("role", role);
        String owner = trim(rule.getOwnerCompanyKey());
        if (owner != null) source.put("ownerCompanyKey", owner);
        if (rule.getCheckHint() != null && !rule.getCheckHint().isBlank()) {
            source.put("checkHint", rule.getCheckHint());
        }
        Citation citation = cite(rule, scope);
        source.put("clauseRef", citation.label);
        source.put("quote", citation.quote);
    }

    private static String roleOf(Rule rule, Rule exec, Rule baseline) {
        if (sameRule(rule, exec)) return "EXECUTION";
        if (sameRule(rule, baseline)) return "BASELINE";
        return "SOURCE";
    }

    private static boolean sameRule(Rule left, Rule right) {
        if (left == right) return true;
        if (left == null || right == null) return false;
        if (left.getId() != null && right.getId() != null) return left.getId().equals(right.getId());
        if (left.getCode() != null && right.getCode() != null) return left.getCode().equals(right.getCode());
        return false;
    }

    private static String sourceKey(Rule rule) {
        if (rule.getId() != null) return "id:" + rule.getId();
        return "code:" + rule.getCode();
    }

    private static String ruleHint(Rule rule) {
        if (rule == null || rule.getCheckHint() == null || rule.getCheckHint().isBlank()) return null;
        return rule.getCheckHint().trim();
    }

    private static String takeGap(List<String> gaps, String code) {
        if (code == null) return null;
        for (int i = 0; i < gaps.size(); i++) {
            String gap = gaps.get(i);
            if (gap == null) continue;
            if (gap.startsWith(code + " ") || gap.equals(code)) {
                gaps.remove(i);
                return gap;
            }
        }
        return null;
    }

    private static String gapText(Rule rule, List<String> missing) {
        List<String> fields = missing == null ? List.of() : missing;
        String labels = fields.stream().map(OpinionComposer::fieldLabel)
                .reduce((a, b) -> a + "、" + b).orElse("");
        String code = rule.getCode() == null ? "" : rule.getCode();
        String name = rule.getName() == null ? "" : rule.getName();
        return code + " " + name + "（黄灯 · 需人工复核）"
                + (labels.isEmpty() ? "：关键事实待补充" : "，缺少：" + labels);
    }

    private Long policyIdOf(Rule rule) {
        if (rule == null || rule.getClauseId() == null || clauses == null) return null;
        try {
            Clause clause = clauses.selectById(rule.getClauseId());
            return clause == null ? null : clause.getPolicyId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String trim(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private static String normalSeverity(String severity) {
        String normalized = com.pcmvp.rule.service.HitSeverity.normalize(severity);
        return normalized == null ? com.pcmvp.rule.service.HitSeverity.YELLOW : normalized;
    }

    /** 同一 mergeKey 分组内黄灯分支的 checkHint 不得因代表选择而丢失。 */
    private String groupCheckHint(List<RuleHit> group, Map<String, Rule> index) {
        for (RuleHit hit : group) {
            Rule rule = index.get(hit.getCode());
            if (rule == null) continue;
            if (rule.getCheckHint() != null && !rule.getCheckHint().isBlank()) {
                return rule.getCheckHint().trim();
            }
        }
        return null;
    }

    /** 同一义务优先展示公司制度，其次展示等级更高的分支。 */
    private Rule representative(List<RuleHit> group, Map<String, Rule> index) {
        Rule best = null;
        for (RuleHit hit : group) {
            Rule candidate = index.get(hit.getCode());
            if (candidate == null) continue;
            if (best == null || better(candidate, best)) best = candidate;
        }
        return best;
    }

    private boolean better(Rule candidate, Rule current) {
        boolean candidateCompany = "COMPANY".equalsIgnoreCase(candidate.getTier());
        boolean currentCompany = "COMPANY".equalsIgnoreCase(current.getTier());
        if (candidateCompany != currentCompany) return candidateCompany;
        boolean candidateCertain = !com.pcmvp.rule.service.RuleReviewPolicy.requiresReview(candidate.getReviewRequired());
        boolean currentCertain = !com.pcmvp.rule.service.RuleReviewPolicy.requiresReview(current.getReviewRequired());
        if (candidateCertain != currentCertain) return candidateCertain;
        return candidate.getId() != null && current.getId() != null && candidate.getId() < current.getId();
    }

    private void fillReason(ObjectNode node, Rule rule, Map<String, Object> fact, ReviewScope scope) {
        String reason = explain(rule, fact);
        Citation citation = cite(rule, scope);
        node.put("clauseRef", citation.label);
        node.put("quote", citation.quote);
        node.put("advice", reason);
    }

    private String explain(Rule rule, Map<String, Object> fact) {
        if (rule == null || rule.getDsl() == null || rule.getDsl().isBlank()) {
            return "规则条件未挂接。";
        }
        try {
            List<Map<String, Object>> conds = om.readValue(rule.getDsl(),
                    new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {});
            StringBuilder values = new StringBuilder();
            StringBuilder requires = new StringBuilder();
            for (Map<String, Object> cond : conds) {
                String field = String.valueOf(cond.get("field"));
                String op = String.valueOf(cond.get("op"));
                Object expected = cond.get("value");
                if ("declaration_material".equals(field) && expected != null) {
                    String material = String.valueOf(expected);
                    if ("submitted".equals(op)) {
                        Object v = fact.get("material:" + material);
                        if (!values.isEmpty()) values.append("，");
                        values.append("材料「").append(material).append("」提交状态：")
                                .append(Boolean.TRUE.equals(v) ? "已提交"
                                        : Boolean.FALSE.equals(v) ? "未提交" : "未核对");
                        if (!requires.isEmpty()) requires.append("，且");
                        requires.append("材料「").append(material).append("」应当已提交");
                    } else if ("stated".equals(op)) {
                        String content = String.valueOf(cond.get("content"));
                        Object v = fact.get("material_content:" + material + ":" + content);
                        if (!values.isEmpty()) values.append("，");
                        values.append("材料「").append(material).append("」内容「").append(content).append("」：")
                                .append(Boolean.TRUE.equals(v) ? "已写明"
                                        : Boolean.FALSE.equals(v) ? "未写明" : "未核对");
                        if (!requires.isEmpty()) requires.append("，且");
                        requires.append("材料「").append(material).append("」应当写明：").append(content);
                    }
                    continue;
                }
                if (!values.isEmpty()) values.append("，");
                values.append(label(field)).append("为 ").append(show(field, fact.get(field)));
                if ("lt_field".equals(op)) {
                    String other = String.valueOf(expected);
                    values.append("，").append(label(other)).append("为 ").append(show(other, fact.get(other)));
                }
                if (!requires.isEmpty()) requires.append("，且");
                if ("eq".equals(op) && (expected == null || "".equals(expected))) {
                    requires.append(label(field)).append("不得为空");
                } else {
                    requires.append(label(field)).append(OP_LABEL.getOrDefault(op, op)).append(" ")
                            .append(expectedText(op, field, expected));
                }
            }
            return "单据取值：" + values + "。规则要求：" + requires + "。";
        } catch (Exception e) {
            return "规则条件无法展开。";
        }
    }

    private Citation cite(Rule rule, ReviewScope scope) {
        if (rule == null) {
            return new Citation("依据未挂接", "");
        }
        if (rule.getClauseId() == null) {
            String ref = rule.getClauseRef() == null || rule.getClauseRef().isBlank()
                    ? "依据未挂接" : rule.getClauseRef();
            return new Citation(ref, "");
        }
        if (clauses == null) {
            return new Citation("依据未挂接", "");
        }
        Clause clause = clauses.selectById(rule.getClauseId());
        if (clause == null || clause.getContent() == null || clause.getContent().isBlank()) {
            return new Citation("依据未挂接", "");
        }
        Policy policy = policies == null ? null : policies.selectById(clause.getPolicyId());
        if (scope != null && !scope.knowledgeLibraryIds().isEmpty()
                && (policy == null || policy.getLibraryId() == null
                || !scope.knowledgeLibraryIds().contains(policy.getLibraryId()))) {
            return new Citation("依据未挂接", "");
        }
        String title = policy == null || policy.getTitle() == null ? "政策" : policy.getTitle();
        String no = clause.getClauseNo() == null ? "" : clause.getClauseNo();
        String quote = clause.getContent().strip();
        if (quote.length() > QUOTE_LIMIT) {
            quote = quote.substring(0, QUOTE_LIMIT) + "…";
        }
        return new Citation("《" + title + "》" + no, quote);
    }

    private static String expectedText(String op, String field, Object expected) {
        if ("lt_field".equals(op)) {
            return label(String.valueOf(expected));
        }
        if (expected instanceof List<?> list) {
            return list.toString();
        }
        return show(field, expected);
    }

    public static String fieldLabel(String field) {
        return label(field);
    }

    /** 字段中文名；命中明细与本类共用同一口径。 */
    public static String label(String field) {
        return FIELD_LABEL.getOrDefault(field, field);
    }

    /** 取值展示（布尔是/否、空值未填）；命中明细与本类共用同一口径。 */
    public static String show(String field, Object value) {
        if (value == null || "".equals(value)) return "未填";
        if (value instanceof Boolean b) {
            if ("exemption".equals(field)) return b ? "符合豁免" : "无";
            if ("counter_guarantee".equals(field)) return b ? "已落实" : "未落实";
            return b ? "是" : "否";
        }
        if ("third_party_assessment_status".equals(field)) {
            String mapped = switch (String.valueOf(value)) {
                case "QUALIFIED" -> "合格";
                case "NOT_PROVIDED" -> "未提供";
                case "UNQUALIFIED" -> "不合格";
                case "UNVERIFIABLE" -> "核验待确认";
                default -> null;
            };
            if (mapped != null) return mapped;
        }
        return String.valueOf(value);
    }

    private record Citation(String label, String quote) {
    }
}
