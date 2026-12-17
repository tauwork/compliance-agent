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

/** 唯一判定入口。表单空值不触发条件；文本缺字段记黄灯（待人工复核），整单不能记绿。 */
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

    /** 表单预审：租赁场景必须显式传条线，只执行该条线的规则；非租赁场景传 null。 */
    public AuditVerdict judgeForm(String businessScenario, Map<String, Object> fact, String leaseSegment) {
        return judge(businessScenario, fact, resolve(businessScenario, leaseSegment), List.of(), leaseSegment);
    }

    /** 单据审核：范围由审核场景给出，租赁场景同样必须显式传条线。 */
    public AuditVerdict judgeText(String businessScenario, Map<String, Object> fact, ReviewScope scope,
                                  List<String> coverage, String leaseSegment) {
        return judge(businessScenario, fact, scope, coverage, leaseSegment);
    }

    private AuditVerdict judge(String businessScenario, Map<String, Object> fact, ReviewScope scope,
                               List<String> coverage, String leaseSegment) {
        LeaseRuleScope.Decision decision = ruleScope.apply(eval.selectRules(businessScenario,
                scope != null && scope.usesRuleSets() ? scope.ruleSetIds() : null, leaseSegment), fact, leaseSegment);
        List<Rule> rules = decision.rules();
        List<Rule> runnable = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        // 三值判定统一用于表单预审与单据审核：MATCH 才进命中；UNDETERMINED 计入待人工核查（黄灯），
        // NO_MATCH（含条件明确不成立）不产生黄灯；抽取不到关键事实不静默放过也不记通过。
        for (Rule rule : rules) {
            DroolsEvalService.Outcome outcome = eval.outcome(rule, fact);
            if (outcome == DroolsEvalService.Outcome.MATCH) {
                runnable.add(rule);
            } else if (outcome == DroolsEvalService.Outcome.UNDETERMINED) {
                List<String> missing = eval.missingFields(rule, fact);
                String labels = missing.stream().map(OpinionComposer::fieldLabel)
                        .reduce((a, b) -> a + "、" + b).orElse("");
                gaps.add(rule.getCode() + " " + rule.getName() + "（黄灯 · 需人工复核）"
                        + (labels.isEmpty() ? "：关键事实待补充" : "，缺少：" + labels));
            }
        }
        List<RuleHit> hits = rules.isEmpty() ? List.of() : eval.evalRules(List.of(fact), runnable);
        String result = verdict(rules.isEmpty(), hits, gaps);
        String hitsJson = composer.render(hits, fact, scope, gaps, coverage);
        List<Map<String, Object>> institutionHits = decision.institutionHits() == null ? List.of()
                : decision.institutionHits().stream().map(InstitutionScopeResolver.Hit::toMap).toList();
        return new AuditVerdict(result, hitsJson, hits, snapshot(fact), gaps, coverage,
                decision.policyIds(), institutionHits);
    }

    private ReviewScope resolve(String businessScenario, String leaseSegment) {
        ReviewScopeResolver resolver = scopes.getIfAvailable();
        if (resolver == null) {
            return ReviewScope.legacy(businessScenario);
        }
        ReviewScope scope = resolver.resolve(businessScenario, leaseSegment);
        return scope == null ? ReviewScope.legacy(businessScenario) : scope;
    }

    static String verdict(boolean noRules, List<RuleHit> hits, List<String> gaps) {
        if (noRules) return "UNCONFIGURED";
        boolean red = hits.stream().anyMatch(h -> com.pcmvp.rule.service.RuleSeverity.isRed(h.getSeverity()));
        boolean yellow = hits.stream().anyMatch(h -> com.pcmvp.rule.service.RuleSeverity.isYellow(h.getSeverity()));
        if (red) return "RED";
        if (yellow) return "YELLOW";
        // 存在 UNDETERMINED 的适用规则（gaps）→ 黄灯，等待审核员人工核查
        if (gaps != null && !gaps.isEmpty()) return "YELLOW";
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
