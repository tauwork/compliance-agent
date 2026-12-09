package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.structure.semantic.ApplicabilityCatalog;
import com.pcmvp.policy.structure.semantic.PolicyScope;
import com.pcmvp.policy.structure.semantic.ScopeOverlap;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleReview;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.service.RuleReviewService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 把一次拆解的候选规则收成待插入草稿和审核待办。 */
@Service
public class RuleDecomposeGate {

    private final RuleMapper rules;
    private final ClauseMapper clauses;
    private final RuleReviewService reviews;
    private final ApplicabilityCatalog applicability;

    public RuleDecomposeGate(RuleMapper rules, ClauseMapper clauses, RuleReviewService reviews,
                             ApplicabilityCatalog applicability) {
        this.rules = rules;
        this.clauses = clauses;
        this.reviews = reviews;
        this.applicability = applicability;
    }

    public RuleAdmission.Result classify(long policyId, List<Rule> incoming) {
        Set<String> scenarios = new HashSet<>();
        Set<Long> clauseIds = new HashSet<>();
        for (Rule rule : incoming) {
            if (rule.getScenario() != null) {
                scenarios.add(rule.getScenario());
            }
            if (rule.getClauseId() != null) {
                clauseIds.add(rule.getClauseId());
            }
        }
        List<Rule> published = scenarios.isEmpty() ? List.of() : rules.selectList(new LambdaQueryWrapper<Rule>()
                .eq(Rule::getStatus, "published")
                .in(Rule::getScenario, scenarios));
        for (Rule rule : published) {
            if (rule.getClauseId() != null) {
                clauseIds.add(rule.getClauseId());
            }
        }
        Map<Long, Long> clausePolicy = new HashMap<>();
        if (!clauseIds.isEmpty()) {
            for (Clause clause : clauses.selectList(new LambdaQueryWrapper<Clause>().in(Clause::getId, clauseIds))) {
                clausePolicy.put(clause.getId(), clause.getPolicyId());
            }
        }
        Map<Long, PolicyScope> scopes = new HashMap<>();
        for (PolicyScope scope : applicability.policies()) {
            scopes.put(scope.policyId(), scope);
        }
        return RuleAdmission.classify(policyId, incoming, published, reviews.resolvedFingerprints(), clausePolicy,
                (left, right) -> scopeLabel(scopes, left, right));
    }

    public void save(long policyId, List<RuleAdmission.Decision> decisions) {
        List<RuleReview> rows = new ArrayList<>();
        for (RuleAdmission.Decision decision : decisions) {
            rows.add(toRow(policyId, decision));
        }
        reviews.replacePending(policyId, rows);
    }

    private static String scopeLabel(Map<Long, PolicyScope> scopes, Long left, Long right) {
        if (left == null || right == null) {
            return null;
        }
        if (left.equals(right)) {
            PolicyScope scope = scopes.get(left);
            return scope == null ? "本文档" : ScopeOverlap.label(scope, scope);
        }
        PolicyScope a = scopes.get(left);
        PolicyScope b = scopes.get(right);
        if (!ScopeOverlap.together(a, b)) {
            return null;
        }
        return ScopeOverlap.label(a, b);
    }

    private static RuleReview toRow(long policyId, RuleAdmission.Decision decision) {
        RuleReview row = new RuleReview();
        row.setFingerprint(decision.fingerprint());
        row.setDecisionType(decision.type());
        row.setScopeLabel(decision.scopeLabel());
        row.setPolicyId(policyId);
        row.setItemId(decision.itemId());
        row.setClauseNo(decision.clauseNo());
        row.setItemText(trim(decision.itemText(), 500));
        row.setProposedDsl(decision.proposedDsl());
        row.setProposedName(trim(decision.proposedName(), 255));
        row.setProposedSeverity(decision.proposedSeverity());
        row.setDetail(trim(decision.detail(), 500));
        Rule left = decision.left();
        Rule right = decision.right();
        if (left != null) {
            row.setScenario(left.getScenario());
            if ("published".equals(left.getStatus())) {
                row.setPublishedRuleId(left.getId());
            } else {
                row.setDraftRuleId(left.getId());
            }
            row.setOtherItemId(left.getItemId());
        }
        if (right != null) {
            if (row.getScenario() == null) {
                row.setScenario(right.getScenario());
            }
            if ("conflict".equals(decision.type()) || "coverage".equals(decision.type())) {
                row.setOtherRuleId(right.getId());
                if (row.getDraftRuleId() == null && !"published".equals(right.getStatus())) {
                    row.setDraftRuleId(right.getId());
                }
            } else if ("new_rule".equals(decision.type()) || row.getDraftRuleId() == null) {
                row.setDraftRuleId(right.getId());
            }
            if (right.getClauseId() != null && "add_basis".equals(decision.type())) {
                row.setClauseId(right.getClauseId());
            }
        }
        if ("coverage".equals(decision.type()) && right != null) {
            row.setOtherRuleId(right.getId());
        }
        return row;
    }

    private static String trim(String text, int max) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace('\n', ' ').trim();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }
}
