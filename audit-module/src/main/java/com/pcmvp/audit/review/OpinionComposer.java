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
            Map.entry("pricing_mode", "定价方式"),
            Map.entry("lease_term_months", "租期（月）"),
            Map.entry("monthly_rent", "租金（万元/月）"),
            Map.entry("market_rent_ref", "市场参考租金（万元/月）"),
            Map.entry("is_renewal", "是否到期续签"));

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
                fillReason(node, rule, fact, scope);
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
