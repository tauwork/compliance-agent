package com.pcmvp.audit.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.overlay.OverlayUnit;
import com.pcmvp.policy.overlay.SuppressedOverlay;
import com.pcmvp.policy.structure.semantic.InstitutionScopeResolver;
import com.pcmvp.policy.structure.semantic.LeaseRuleScope;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DroolsEvalService;
import com.pcmvp.rule.service.DroolsEvalService.MaterialGate;
import com.pcmvp.rule.service.HitSeverity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        List<OverlayUnit> units = decision.overlayUnits();
        if (units != null && !units.isEmpty()) {
            return judgeOverlay(decision, units, fact, scope, coverage);
        }
        List<Rule> rules = decision.rules();
        List<Rule> runnable = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        // 材料门控：有 submitted 规则的材料未提交时只亮材料缺失规则；只有 stated 规则的缺失材料只亮代表规则
        MaterialGate gate = eval.materialGate(rules, fact);
        // 三值判定统一用于表单预审与单据审核：MATCH 才进命中；UNDETERMINED 计入待人工核查（黄灯），
        // NO_MATCH（含条件明确不成立）不产生黄灯；抽取不到关键事实不静默放过也不记通过。
        for (Rule rule : rules) {
            DroolsEvalService.Outcome outcome = eval.outcome(rule, fact, gate);
            if (outcome == DroolsEvalService.Outcome.MATCH) {
                runnable.add(rule);
            } else if (outcome == DroolsEvalService.Outcome.UNDETERMINED) {
                gaps.add(gapText(rule, eval.missingFields(rule, fact)));
            }
        }
        List<RuleHit> hits = rules.isEmpty() ? List.of() : eval.evalRules(List.of(fact), runnable, gate);
        String result = verdict(rules.isEmpty(), hits, gaps);
        String hitsJson = composer.render(hits, fact, scope, gaps, coverage);
        return new AuditVerdict(result, hitsJson, hits, snapshot(fact), gaps, coverage,
                decision.policyIds(), institutionHits(decision));
    }

    /** 租赁分层叠加路径：每个执行单元只判定一次，命中/黄灯不重复。 */
    private AuditVerdict judgeOverlay(LeaseRuleScope.Decision decision, List<OverlayUnit> units,
                                      Map<String, Object> fact, ReviewScope scope, List<String> coverage) {
        List<RuleHit> hits = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        Map<String, Boolean> baselineHitByExecCode = new LinkedHashMap<>();
        Set<String> matchedUnitCodes = new LinkedHashSet<>();
        Map<String, DroolsEvalService.Outcome> outcomeByExecCode = new LinkedHashMap<>();
        Map<String, List<String>> missingByExecCode = new LinkedHashMap<>();
        List<SuppressedOverlay> anomalies = new ArrayList<>();
        Set<String> anomalyKeys = new LinkedHashSet<>();
        List<Rule> gateRules = new ArrayList<>();
        for (OverlayUnit unit : units) {
            if (unit.executionRule() != null) gateRules.add(unit.executionRule());
            if (unit.baselineRule() != null) gateRules.add(unit.baselineRule());
        }
        MaterialGate gate = eval.materialGate(gateRules, fact);

        for (OverlayUnit unit : units) {
            Rule exec = unit.executionRule();
            if (exec == null) continue;
            String code = exec.getCode();
            DroolsEvalService.Outcome outcome = eval.outcome(exec, fact, gate);
            outcomeByExecCode.put(code, outcome);
            if (outcome == DroolsEvalService.Outcome.MATCH) {
                matchedUnitCodes.add(code);
                hits.add(new RuleHit(code, exec.getName(),
                        HitSeverity.fromReviewRequired(exec.getReviewRequired()), 0));
            } else if (outcome == DroolsEvalService.Outcome.UNDETERMINED) {
                List<String> missing = eval.missingFields(exec, fact);
                missingByExecCode.put(code, missing);
                gaps.add(gapText(exec, missing));
            }
            Rule baseline = unit.baselineRule();
            if (baseline != null) {
                boolean baselineHit;
                if (sameRule(exec, baseline)) {
                    baselineHit = outcome == DroolsEvalService.Outcome.MATCH;
                } else {
                    baselineHit = eval.outcome(baseline, fact, gate) == DroolsEvalService.Outcome.MATCH;
                }
                baselineHitByExecCode.put(code, baselineHit);
            }
            for (SuppressedOverlay overlay : unit.suppressedOverlays()) {
                if (overlay == null || overlay.rule() == null) continue;
                String key = overlay.rule().getId() != null
                        ? "id:" + overlay.rule().getId() : "code:" + overlay.rule().getCode();
                if (anomalyKeys.add(key)) anomalies.add(overlay);
            }
        }

        OverlayResult result = new OverlayResult(units, baselineHitByExecCode, matchedUnitCodes,
                outcomeByExecCode, missingByExecCode, anomalies);
        String verdictResult = verdict(decision.rules().isEmpty(), hits, gaps);
        String hitsJson = composer.render(hits, fact, scope, gaps, coverage, result);
        return new AuditVerdict(verdictResult, hitsJson, hits, snapshot(fact), gaps, coverage,
                decision.policyIds(), institutionHits(decision), result);
    }

    private static String gapText(Rule rule, List<String> missing) {
        String labels = missing.stream().map(OpinionComposer::fieldLabel)
                .reduce((a, b) -> a + "、" + b).orElse("");
        return rule.getCode() + " " + rule.getName() + "（黄灯 · 需人工复核）"
                + (labels.isEmpty() ? "：关键事实待补充" : "，缺少：" + labels);
    }

    private static boolean sameRule(Rule left, Rule right) {
        if (left == right) return true;
        if (left == null || right == null) return false;
        if (left.getId() != null && right.getId() != null) return left.getId().equals(right.getId());
        return left.getCode() != null && left.getCode().equals(right.getCode());
    }

    private static List<Map<String, Object>> institutionHits(LeaseRuleScope.Decision decision) {
        return decision.institutionHits() == null ? List.of()
                : decision.institutionHits().stream().map(InstitutionScopeResolver.Hit::toMap).toList();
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
        boolean red = hits.stream().anyMatch(h -> com.pcmvp.rule.service.HitSeverity.isRed(h.getSeverity()));
        boolean yellow = hits.stream().anyMatch(h -> com.pcmvp.rule.service.HitSeverity.isYellow(h.getSeverity()));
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
