package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.structure.semantic.ScopeOverlap;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleReview;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.service.RuleReviewService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 把一次拆解的候选规则收成待插入草稿和审核待办。 */
@Service
public class RuleDecomposeGate {

    private final RuleMapper rules;
    private final ClauseMapper clauses;
    private final RuleReviewService reviews;
    private final PolicyMapper policies;
    private final RuleSourceMapper sources;

    public RuleDecomposeGate(RuleMapper rules, ClauseMapper clauses, RuleReviewService reviews,
                             PolicyMapper policies, RuleSourceMapper sources) {
        this.rules = rules;
        this.clauses = clauses;
        this.reviews = reviews;
        this.policies = policies;
        this.sources = sources;
    }

    /**
     * 一次拆解相对已发布规则的差异。
     * <p>已发布规则只取同条线的：政府政策拆出的规则不会和集体已发布规则互相报冲突。
     * 条线已并入待办指纹，另一条线的已解决待办不会压掉本条线同指纹的新规则。
     */
    public RuleAdmission.Result classify(long policyId, String leaseSegment, List<Rule> incoming) {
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
                        .in(Rule::getScenario, scenarios)).stream()
                .filter(rule -> !LeaseSegment.isLease(rule.getScenario())
                        || Objects.equals(leaseSegment, rule.getLeaseSegment()))
                .toList();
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
        // 已发布规则的现有来源：重新拆分时同一(政策, 条款)不再重复生成待办
        Set<String> existingSources = new HashSet<>();
        List<Long> publishedIds = published.stream().map(Rule::getId).filter(Objects::nonNull).toList();
        if (!publishedIds.isEmpty()) {
            for (RuleSource source : sources.selectList(new LambdaQueryWrapper<RuleSource>()
                    .in(RuleSource::getRuleId, publishedIds))) {
                if (source.getPolicyId() != null && source.getClauseId() != null) {
                    existingSources.add(RuleAdmission.sourceKey(source.getRuleId(),
                            source.getPolicyId(), source.getClauseId()));
                }
            }
        }
        // 重叠提示直接以 policy 表为准：title + 生效/失效日期拼文案，静态适用范围维度已下线
        Map<Long, ScopeOverlap.Scope> scopes = new HashMap<>();
        Set<Long> policyIds = new HashSet<>(clausePolicy.values());
        policyIds.add(policyId);
        if (!policyIds.isEmpty()) {
            for (Policy policy : policies.selectList(new LambdaQueryWrapper<Policy>().in(Policy::getId, policyIds))) {
                scopes.put(policy.getId(), new ScopeOverlap.Scope(policy.getId(), policy.getTitle(),
                        policy.getEffectDate(), policy.getExpireDate()));
            }
        }
        return RuleAdmission.classify(policyId, leaseSegment, incoming, published, reviews.resolvedFingerprints(),
                existingSources, clausePolicy, (left, right) -> scopeLabel(scopes, left, right));
    }

    public void save(long policyId, List<RuleAdmission.Decision> decisions) {
        List<RuleReview> rows = new ArrayList<>();
        for (RuleAdmission.Decision decision : decisions) {
            rows.add(toRow(policyId, decision));
        }
        reviews.replacePending(policyId, rows);
    }

    private static String scopeLabel(Map<Long, ScopeOverlap.Scope> scopes, Long left, Long right) {
        if (left == null || right == null) {
            return null;
        }
        if (left.equals(right)) {
            return "本文档";
        }
        ScopeOverlap.Scope a = scopes.get(left);
        ScopeOverlap.Scope b = scopes.get(right);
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
        row.setProposedReviewRequired(decision.proposedReviewRequired());
        row.setDetail(trim(decision.detail(), 500));
        row.setCheckHint(decision.proposedCheckHint());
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
