package com.pcmvp.audit.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.model.RuleHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
            Map.entry("lease_method", "招租方式"),
            Map.entry("nonpublic_reason", "非公开理由"),
            Map.entry("nonpublic_support", "非公开材料"),
            Map.entry("nonpublic_lawfulness", "非公开合法性"),
            Map.entry("entity_type", "单位类型"),
            Map.entry("appraised_rent", "评估租金（万元/月）"),
            Map.entry("extension_months", "延续执行（月）"),
            Map.entry("rent_adjust_clause", "约定年度调租"),
            Map.entry("sublease_clause", "约定不得转租"),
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
            Map.entry("bidder_count", "报名人数"),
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
            Map.entry("contract_terms_complete", "合同必备条款完整"),
            Map.entry("contract_terms_missing", "合同缺失条款"),
            Map.entry("contract_term_party", "合同条款-当事人及住所"),
            Map.entry("contract_term_property", "合同条款-物业基本情况"),
            Map.entry("contract_term_use_term", "合同条款-用途和期限"),
            Map.entry("contract_term_rent", "合同条款-租金及调整支付"),
            Map.entry("contract_term_delivery", "合同条款-交付日期"),
            Map.entry("contract_term_repair", "合同条款-使用要求和修缮责任"),
            Map.entry("contract_term_safety", "合同条款-安全管理责任"),
            Map.entry("contract_term_sublease", "合同条款-转租约定"),
            Map.entry("contract_term_return_state", "合同条款-返还状态和增添物"),
            Map.entry("contract_term_change_terminate", "合同条款-变更解除条件"),
            Map.entry("contract_term_breach", "合同条款-违约责任"),
            Map.entry("contract_term_dispute", "合同条款-纠纷解决方式"),
            Map.entry("contract_term_law", "合同条款-法律适用"),
            Map.entry("material_plan_submitted", "是否提交出租方案"),
            Map.entry("material_plan_location", "出租方案-地理位置"),
            Map.entry("material_plan_ownership", "出租方案-产权情况"),
            Map.entry("material_plan_status", "出租方案-实物现状"),
            Map.entry("material_plan_reason", "出租方案-出租理由"),
            Map.entry("material_plan_method", "出租方案-招租方式"),
            Map.entry("material_plan_area", "出租方案-出租面积"),
            Map.entry("material_plan_term", "出租方案-出租期限"),
            Map.entry("material_plan_price", "出租方案-月租金评估价或底价"),
            Map.entry("material_plan_operation", "出租方案-是否委托运营"),
            Map.entry("material_form_submitted", "是否提交申报审批表"),
            Map.entry("property_coowned", "物业是否共有产权"),
            Map.entry("nonpublic_tenant_proof", "非公开-承租方主体证明"),
            Map.entry("nonpublic_intent_agreement", "非公开-意向协议"));

    /** 合同缺失条款 JSON 里的 key → 中文名，用于意见单补全缺失清单。 */
    private static final Map<String, String> TERM_LABEL = Map.ofEntries(
            Map.entry("party", "当事人及住所"),
            Map.entry("property", "物业基本情况"),
            Map.entry("use_term", "用途和期限"),
            Map.entry("rent", "租金及调整支付"),
            Map.entry("delivery", "交付日期"),
            Map.entry("repair", "使用要求和修缮责任"),
            Map.entry("safety", "安全管理责任"),
            Map.entry("sublease", "转租约定"),
            Map.entry("return_state", "返还状态和增添物"),
            Map.entry("change_terminate", "变更解除条件"),
            Map.entry("breach", "违约责任"),
            Map.entry("dispute", "纠纷解决方式"),
            Map.entry("law", "法律适用"));

    private static final Map<String, String> OP_LABEL = Map.of(
            "eq", "等于",
            "neq", "不等于",
            "gt", "大于",
            "gte", "大于等于",
            "lt", "小于",
            "lte", "小于等于",
            "in", "属于",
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
        return render(hits, fact, scope, gaps, coverage, Map.of());
    }

    /** contentNotes：内容核查规则编码到核查结果的对应关系，用于说明命中的依据。 */
    public String render(List<RuleHit> hits, Map<String, Object> fact, ReviewScope scope,
                         List<String> gaps, List<String> coverage, Map<String, String> contentNotes) {
        try {
            Map<String, Rule> index = new HashMap<>();
            for (Rule rule : rules.selectList(null)) {
                index.put(rule.getCode(), rule);
            }
            ArrayNode arr = om.createArrayNode();
            for (RuleHit hit : hits) {
                Rule rule = index.get(hit.getCode());
                ObjectNode node = arr.addObject();
                node.put("code", hit.getCode());
                node.put("name", hit.getName());
                node.put("severity", hit.getSeverity());
                node.put("status", "hit");
                fillReason(node, rule, fact, scope, contentNotes);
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

    private void fillReason(ObjectNode node, Rule rule, Map<String, Object> fact, ReviewScope scope,
                            Map<String, String> contentNotes) {
        String reason = explain(rule, fact, contentNotes);
        String missing = missingTerms(fact);
        if (!missing.isBlank()) {
            reason = reason + "合同缺少必备条款：" + missing + "。";
        }
        Citation citation = cite(rule, scope);
        node.put("clauseRef", citation.label);
        node.put("quote", citation.quote);
        node.put("advice", reason);
    }

    /** contract_terms_complete=false 时，把 contract_terms_missing 的 key 翻成中文清单。 */
    private static String missingTerms(Map<String, Object> fact) {
        if (!Boolean.FALSE.equals(fact.get("contract_terms_complete"))) return "";
        Object raw = fact.get("contract_terms_missing");
        if (raw == null || String.valueOf(raw).isBlank()) return "";
        StringBuilder sb = new StringBuilder();
        for (String key : String.valueOf(raw).split("[,，、]")) {
            String k = key.trim();
            if (k.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append("、");
            sb.append(TERM_LABEL.getOrDefault(k, k));
        }
        return sb.toString();
    }

    private String explain(Rule rule, Map<String, Object> fact, Map<String, String> contentNotes) {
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
                if ("must_state".equals(op)) {
                    if (!values.isEmpty()) values.append("，");
                    values.append("核查结果：").append(contentNotes.containsKey(rule.getCode())
                            ? contentNotes.get(rule.getCode()) : "未核查");
                    if (!requires.isEmpty()) requires.append("，且");
                    requires.append("《").append(label(field)).append("》应当写明：").append(expected);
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
        Clause clause = clauses.selectById(rule.getClauseId());
        if (clause == null || clause.getContent() == null || clause.getContent().isBlank()) {
            return new Citation("依据未挂接", "");
        }
        Policy policy = policies.selectById(clause.getPolicyId());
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

    private static String label(String field) {
        return FIELD_LABEL.getOrDefault(field, field);
    }

    private static String show(String field, Object value) {
        if (value == null || "".equals(value)) return "未填";
        if (value instanceof Boolean b) {
            if ("exemption".equals(field)) return b ? "符合豁免" : "无";
            if ("counter_guarantee".equals(field)) return b ? "已落实" : "未落实";
            return b ? "是" : "否";
        }
        return String.valueOf(value);
    }

    private record Citation(String label, String quote) {
    }
}
