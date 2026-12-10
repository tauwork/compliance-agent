package com.pcmvp.audit.review;

import com.fasterxml.jackson.databind.ObjectMapper;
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
    private final ObjectProvider<ContentCheckService> contentChecks;
    private final ObjectMapper om = new ObjectMapper();

    public AuditEngine(DroolsEvalService eval, OpinionComposer composer,
                       ObjectProvider<ReviewScopeResolver> scopes, LeaseRuleScope ruleScope,
                       ObjectProvider<ContentCheckService> contentChecks) {
        this.eval = eval;
        this.composer = composer;
        this.scopes = scopes;
        this.ruleScope = ruleScope;
        this.contentChecks = contentChecks;
    }

    public AuditVerdict judgeForm(String businessScenario, Map<String, Object> fact) {
        return judgeForm(businessScenario, fact, List.of());
    }

    /** 带文件的表单预审：内容核查规则会阅读这些文件。 */
    public AuditVerdict judgeForm(String businessScenario, Map<String, Object> fact,
                                 List<ContentCheckService.SourceDocument> documents) {
        ReviewScope scope = resolve(businessScenario);
        return judge(businessScenario, fact, scope, false, List.of(), documents);
    }

    public AuditVerdict judgeText(String businessScenario, Map<String, Object> fact, ReviewScope scope,
                                  List<String> coverage) {
        return judgeText(businessScenario, fact, scope, coverage, List.of());
    }

    public AuditVerdict judgeText(String businessScenario, Map<String, Object> fact, ReviewScope scope,
                                  List<String> coverage, List<ContentCheckService.SourceDocument> documents) {
        return judge(businessScenario, fact, scope, true, coverage, documents);
    }

    private AuditVerdict judge(String businessScenario, Map<String, Object> fact, ReviewScope scope,
                               boolean requireFields, List<String> coverage,
                               List<ContentCheckService.SourceDocument> documents) {
        LeaseRuleScope.Decision decision = ruleScope.apply(eval.selectRules(businessScenario,
                scope != null && scope.usesRuleSets() ? scope.ruleSetIds() : null), fact);
        List<Rule> rules = new ArrayList<>();
        List<Rule> contentRules = new ArrayList<>();
        for (Rule rule : decision.rules()) {
            if (isContentRule(rule)) {
                contentRules.add(rule);
            } else {
                rules.add(rule);
            }
        }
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
        hits = new ArrayList<>(hits);
        Map<String, String> contentNotes = new java.util.LinkedHashMap<>();
        checkContent(contentRules, documents, hits, gaps, contentNotes);
        String result = verdict(rules.isEmpty() && contentRules.isEmpty(), hits, gaps);
        String hitsJson = composer.render(hits, fact, scope, gaps, coverage, contentNotes);
        return new AuditVerdict(result, hitsJson, hits, snapshot(fact), gaps, coverage, decision.policyIds());
    }

    /** 内容核查规则：按规则类型认定。 */
    public static boolean isContentRule(Rule rule) {
        return rule != null && "CONTENT".equals(rule.getRuleKind());
    }

    /**
     * 内容核查：确认未写明才命中（预警）；无法判断记为待确认，不算违规；已写明不产生任何输出。
     */
    private void checkContent(List<Rule> contentRules, List<ContentCheckService.SourceDocument> documents,
                              List<RuleHit> hits, List<String> gaps, Map<String, String> contentNotes) {
        if (contentRules.isEmpty()) {
            return;
        }
        ContentCheckService checker = contentChecks.getIfAvailable();
        Map<String, ContentCheckService.Check> results = checker == null
                ? Map.of() : checker.check(contentRules, documents == null ? List.of() : documents);
        for (Rule rule : contentRules) {
            ContentCheckService.Check check = results.get(rule.getCode());
            if (check == null) {
                check = new ContentCheckService.Check(ContentCheckService.UNKNOWN, "", "没有返回核查结果");
            }
            if (ContentCheckService.MISSING.equals(check.status())) {
                hits.add(new RuleHit(rule.getCode(), rule.getName(), rule.getSeverity(), 0));
                contentNotes.put(rule.getCode(), "未写明" + note(check));
            } else if (ContentCheckService.UNKNOWN.equals(check.status())) {
                gaps.add(rule.getCode() + " " + rule.getName() + " 待确认" + note(check));
                contentNotes.put(rule.getCode(), "无法判断，需人工确认" + note(check));
            } else {
                contentNotes.put(rule.getCode(), "已写明" + note(check));
            }
        }
    }

    private static String note(ContentCheckService.Check check) {
        return check.note() == null || check.note().isBlank() ? "" : "：" + check.note();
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
