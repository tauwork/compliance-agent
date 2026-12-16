package com.pcmvp.audit.review;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.rule.domain.RulePredicate;
import com.pcmvp.rule.mapper.RulePredicateMapper;
import com.pcmvp.rule.service.DroolsEvalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 例外谓词派生求值器：读取 rule_predicate 中启用的派生谓词行（branches / applies_field / applies_value），
 * 按分支三态求值结果写入派生字段（LAWFUL / UNLAWFUL / UNVERIFIED）。
 * 只实现通用求值器，不认识任何具体政策的情形清单。
 */
@Component
public class PredicateDerivedEvaluator {

    private static final Logger log = LoggerFactory.getLogger(PredicateDerivedEvaluator.class);

    public static final String LAWFUL = "LAWFUL";
    public static final String UNLAWFUL = "UNLAWFUL";
    public static final String UNVERIFIED = "UNVERIFIED";

    private final RulePredicateMapper predicates;
    private final ObjectMapper om = new ObjectMapper();

    public PredicateDerivedEvaluator(RulePredicateMapper predicates) {
        this.predicates = predicates;
    }

    public void evaluate(Map<String, Object> fact) {
        if (fact == null || predicates == null) {
            return;
        }
        List<RulePredicate> rows;
        try {
            rows = predicates.selectList(new LambdaQueryWrapper<RulePredicate>()
                    .eq(RulePredicate::getEnabled, true)
                    .isNotNull(RulePredicate::getDerivedField)
                    .ne(RulePredicate::getDerivedField, ""));
        } catch (Exception e) {
            log.warn("load rule_predicate failed, skip derived evaluation", e);
            return;
        }
        if (rows == null) {
            return;
        }
        for (RulePredicate row : rows) {
            String derived = row.getDerivedField();
            if (derived == null || derived.isBlank()) {
                continue;
            }
            String branches = row.getBranches();
            if (branches == null || branches.isBlank()) {
                // 无分支配置的谓词（如既有非公开合法性）由各自既有逻辑负责，不在此覆盖
                continue;
            }
            if (row.getAppliesField() != null && !row.getAppliesField().isBlank()
                    && !applies(fact.get(row.getAppliesField()), row.getAppliesValue())) {
                fact.remove(derived);
                continue;
            }
            String conclusion = derive(branches, fact);
            if (conclusion != null) {
                fact.put(derived, conclusion);
            }
        }
    }

    private static boolean applies(Object actual, String expected) {
        if (actual == null || expected == null) {
            return false;
        }
        String text = String.valueOf(actual).trim();
        return !text.isEmpty() && text.equals(expected.trim());
    }

    private String derive(String branchesJson, Map<String, Object> fact) {
        JsonNode arr;
        try {
            arr = om.readTree(branchesJson);
        } catch (Exception e) {
            log.warn("parse predicate branches failed: {}", branchesJson, e);
            return null;
        }
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            return null;
        }
        boolean unknownBranch = false;
        for (JsonNode branch : arr) {
            JsonNode dsl = branch.path("dsl");
            if (!dsl.isArray() || dsl.isEmpty()) {
                unknownBranch = true;
                continue;
            }
            String state = evaluateBranch(dsl, fact);
            if ("TRUE".equals(state)) {
                return LAWFUL;
            }
            if ("UNKNOWN".equals(state)) {
                unknownBranch = true;
            }
        }
        return unknownBranch ? UNVERIFIED : UNLAWFUL;
    }

    private String evaluateBranch(JsonNode dsl, Map<String, Object> fact) {
        boolean unknown = false;
        for (JsonNode node : dsl) {
            Map<String, Object> cond = om.convertValue(node, new TypeReference<Map<String, Object>>() {});
            Boolean result = DroolsEvalService.ternary(cond, fact);
            if (result == null) {
                unknown = true;
            } else if (!result) {
                return "FALSE";
            }
        }
        return unknown ? "UNKNOWN" : "TRUE";
    }
}
