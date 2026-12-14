package com.pcmvp.audit.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.structure.semantic.InstitutionScopeResolver;
import com.pcmvp.policy.structure.semantic.LeaseRuleScope;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DroolsEvalService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 唯一判定入口。表单空值不触发条件；文本缺字段记无法判定，整单不能记绿。 */
@Service
public class AuditEngine {

    private final DroolsEvalService eval;
    private final OpinionComposer composer;
    private final ObjectProvider<ReviewScopeResolver> scopes;
    private final LeaseRuleScope ruleScope;
    private final ObjectMapper om = new ObjectMapper();

    public AuditEngine(DroolsEvalService eval, OpinionComposer composer,
                       ObjectProvider<ReviewScopeResolver> scopes, LeaseRuleScope ruleScope) {
        this.eval = eval;
        this.composer = composer;
        this.scopes = scopes;
        this.ruleScope = ruleScope;
    }

    public AuditVerdict judgeForm(String businessScenario, Map<String, Object> fact) {
        return judge(businessScenario, fact, resolve(businessScenario), false, List.of());
    }

    public AuditVerdict judgeText(String businessScenario, Map<String, Object> fact, ReviewScope scope,
                                  List<String> coverage) {
        return judge(businessScenario, fact, scope, true, coverage);
    }

    private AuditVerdict judge(String businessScenario, Map<String, Object> fact, ReviewScope scope,
                               boolean requireFields, List<String> coverage) {
        LeaseRuleScope.Decision decision = ruleScope.apply(eval.selectRules(businessScenario,
                scope != null && scope.usesRuleSets() ? scope.ruleSetIds() : null), fact);
        List<Rule> rules = decision.rules();
        List<Rule> runnable = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        if (requireFields) {
            for (Rule rule : rules) {
                List<String> missing = eval.missingFields(rule, fact);
                if (missing.isEmpty()) {
                    runnable.add(rule);
                } else {
                    gaps.add(rule.getCode() + " " + rule.getName() + " 缺少："
                            + missing.stream().map(OpinionComposer::fieldLabel).reduce((a, b) -> a + "、" + b).orElse(""));
                }
            }
        } else {
            runnable.addAll(rules);
        }
        List<RuleHit> hits = rules.isEmpty() ? List.of() : eval.evalRules(List.of(fact), runnable);
        String result = verdict(rules.isEmpty(), hits, gaps);
        String hitsJson = composer.render(hits, fact, scope, gaps, coverage);
        List<Map<String, Object>> institutionHits = decision.institutionHits() == null ? List.of()
                : decision.institutionHits().stream().map(InstitutionScopeResolver.Hit::toMap).toList();
        return new AuditVerdict(result, hitsJson, hits, snapshot(fact), gaps, coverage,
                decision.policyIds(), institutionHits);
    }

    private ReviewScope resolve(String businessScenario) {
        ReviewScopeResolver resolver = scopes.getIfAvailable();
        if (resolver == null) {
            return ReviewScope.legacy(businessScenario);
        }
        ReviewScope scope = resolver.resolve(businessScenario);
        return scope == null ? ReviewScope.legacy(businessScenario) : scope;
    }

    static String verdict(boolean noRules, List<RuleHit> hits, List<String> gaps) {
        if (noRules) return "UNCONFIGURED";
        boolean red = hits.stream().anyMatch(h -> "红".equals(h.getSeverity()));
        boolean yellow = hits.stream().anyMatch(h -> "黄".equals(h.getSeverity()));
        if (red) return "RED";
        if (yellow) return "YELLOW";
        if (gaps != null && !gaps.isEmpty()) return "UNDETERMINED";
        return "PASS";
    }

    private String snapshot(Map<String, Object> fact) {
        try {
            return om.writeValueAsString(fact);
        } catch (Exception e) {
            return "{}";
        }
    }
}
