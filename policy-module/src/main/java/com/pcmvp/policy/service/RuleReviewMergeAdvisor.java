package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.overlay.RuleOverlayPlanner;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.service.ReviewMergeAdvisor;
import com.pcmvp.rule.service.RuleMergeKey;
import com.pcmvp.rule.service.RuleStrictness;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 审核待办的合并建议：新规则草稿与已发布规则是否同一义务、严格度关系，
 * 以及同一批待审核草稿里哪些可以互相合并。只做提示，真正合并仍由用户在审核页确认。
 *
 * <p>同一义务家族与合并预览口径一致：场景 + 条线 + 义务阶段 + 适用范围
 * （规则侧没有条款标题，用所在条款标题推导义务阶段）。同一家族内：
 * 条件维度相同且严格度可比的草稿属于同一分支的重复，可保留最严一条、其余并入；
 * 条件维度不同或不可比较的是同一义务的不同分支，只提示同属一项义务，各自保留发布。
 */
@Component
public class RuleReviewMergeAdvisor implements ReviewMergeAdvisor {

    private final RuleMapper rules;
    private final ClauseMapper clauses;
    @Autowired(required = false)
    private PolicyMapper policies;

    public RuleReviewMergeAdvisor(RuleMapper rules, ClauseMapper clauses) {
        this.rules = rules;
        this.clauses = clauses;
    }

    @Override
    public void annotate(List<Map<String, Object>> items) {
        if (items == null || items.isEmpty()) return;
        List<Rule> allRules = rules.selectList(null);
        Map<Long, Rule> ruleById = new HashMap<>();
        Set<Long> clauseIds = new HashSet<>();
        for (Rule rule : allRules) {
            ruleById.put(rule.getId(), rule);
            if (rule.getClauseId() != null) clauseIds.add(rule.getClauseId());
        }
        Map<Long, Clause> clauseById = new HashMap<>();
        if (!clauseIds.isEmpty()) {
            for (Clause clause : clauses.selectBatchIds(clauseIds)) {
                clauseById.put(clause.getId(), clause);
            }
        }
        Map<Long, Policy> policyById = new HashMap<>();
        if (policies != null) {
            Set<Long> policyIds = new HashSet<>();
            for (Clause clause : clauseById.values()) {
                if (clause.getPolicyId() != null) policyIds.add(clause.getPolicyId());
            }
            if (!policyIds.isEmpty()) {
                List<Policy> rows = policies.selectList(new LambdaQueryWrapper<Policy>()
                        .in(Policy::getId, policyIds));
                if (rows != null) {
                    for (Policy policy : rows) policyById.put(policy.getId(), policy);
                }
            }
        }
        List<Rule> published = allRules.stream().filter(RuleReviewMergeAdvisor::isEffectivePublished).toList();
        Map<Long, DraftSig> sigCache = new HashMap<>();
        for (Map<String, Object> item : items) {
            if (!"new_rule".equals(item.get("decisionType"))) continue;
            Long draftId = longValue(item.get("draftRuleId"));
            Rule draft = draftId == null ? null : ruleById.get(draftId);
            if (draft == null) continue;
            DraftSig sig = sigCache.computeIfAbsent(draftId, id -> draftSig(draft, clauseById, policyById));
            if (sig == null) continue;

            // 同批待审核草稿里同一义务家族的规则（用于展示同一义务分支数量）
            List<Rule> familyDrafts = new ArrayList<>();
            // 与当前草稿严格度可比较的规则才属于同一分支；同材料名但内容不同的要求不可比较
            List<Rule> comparableDrafts = new ArrayList<>();
            for (Map<String, Object> other : items) {
                if (!"new_rule".equals(other.get("decisionType"))) continue;
                Long otherId = longValue(other.get("draftRuleId"));
                Rule otherRule = otherId == null ? null : ruleById.get(otherId);
                if (otherRule == null || !"draft".equals(otherRule.getStatus())) continue;
                DraftSig otherSig = sigCache.computeIfAbsent(otherId,
                        id -> draftSig(otherRule, clauseById, policyById));
                if (otherSig == null || !otherSig.sameFamily(sig)) continue;
                familyDrafts.add(otherRule);
                if (Objects.equals(otherRule.getId(), draft.getId())) {
                    comparableDrafts.add(otherRule);
                    continue;
                }
                RuleStrictness.Relation relation = RuleStrictness.compare(
                        otherRule.getDsl(), otherRule.getReviewRequired(), draft.getDsl(), draft.getReviewRequired());
                if (relation != RuleStrictness.Relation.INCOMPARABLE) {
                    comparableDrafts.add(otherRule);
                }
            }

            // 同分支内最严的一条为保留项；被它覆盖的（同标准/更宽）才可并入
            comparableDrafts.sort(keeperFirst);
            Rule branchKeeper = comparableDrafts.isEmpty() ? draft : comparableDrafts.get(0);
            List<Rule> duplicateGroup = new ArrayList<>();
            duplicateGroup.add(branchKeeper);
            for (Rule other : comparableDrafts) {
                if (Objects.equals(other.getId(), branchKeeper.getId())) continue;
                RuleStrictness.Relation rel = RuleStrictness.compare(
                        other.getDsl(), other.getReviewRequired(),
                        branchKeeper.getDsl(), branchKeeper.getReviewRequired());
                if (rel == RuleStrictness.Relation.EQUAL || rel == RuleStrictness.Relation.LOOSER) {
                    duplicateGroup.add(other);
                }
            }
            boolean draftInDuplicateGroup = duplicateGroup.stream()
                    .anyMatch(r -> Objects.equals(r.getId(), draft.getId()));
            boolean groupMergeable = draftInDuplicateGroup && duplicateGroup.size() > 1;
            Long keeperId = groupMergeable ? branchKeeper.getId() : null;
            String keeperRelation = null;
            if (groupMergeable) {
                keeperRelation = Objects.equals(draft.getId(), branchKeeper.getId()) ? "EQUAL"
                        : RuleStrictness.compare(draft.getDsl(), draft.getReviewRequired(),
                                branchKeeper.getDsl(), branchKeeper.getReviewRequired()).name();
            }

            Rule candidate = null;
            RuleStrictness.Relation bestRelation = null;
            int bestScore = -1;
            for (Rule pub : published) {
                DraftSig pubSig = draftSig(pub, clauseById, policyById);
                if (pubSig == null || !pubSig.sameFamily(sig)) continue;
                RuleStrictness.Relation relation = RuleStrictness.compare(
                        draft.getDsl(), draft.getReviewRequired(), pub.getDsl(), pub.getReviewRequired());
                int score = switch (relation) {
                    case EQUAL -> 4;
                    case LOOSER -> 3;
                    case STRICTER -> 2;
                    case INCOMPARABLE -> 1;
                };
                if (score > bestScore) {
                    bestScore = score;
                    candidate = pub;
                    bestRelation = relation;
                }
            }

            Map<String, Object> merge = new LinkedHashMap<>();
            String kind;
            if (groupMergeable) {
                kind = "DRAFT_GROUP";
            } else if (candidate != null) {
                kind = "PUBLISHED";
            } else if (familyDrafts.size() > 1) {
                kind = "OBLIGATION_BRANCHES";
            } else {
                kind = null;
            }
            String relationName = candidate == null ? null : bestRelation.name();
            String defaultAction;
            if (groupMergeable) {
                defaultAction = "merge_group";
            } else if (candidate == null) {
                defaultAction = "approve";
            } else if (relationName.equals("EQUAL") || relationName.equals("LOOSER")) {
                defaultAction = "merge_into";
            } else if (relationName.equals("STRICTER")) {
                defaultAction = "publish_branch";
            } else {
                defaultAction = "approve";
            }
            merge.put("mergeable", groupMergeable
                    || (candidate != null && bestRelation != RuleStrictness.Relation.INCOMPARABLE));
            merge.put("kind", kind);
            merge.put("relation", relationName);
            merge.put("candidate", candidate == null ? null : brief(candidate));
            merge.put("groupSize", groupMergeable ? duplicateGroup.size() : 1);
            merge.put("groupRuleIds", groupMergeable
                    ? duplicateGroup.stream().map(Rule::getId).toList()
                    : List.of(draft.getId()));
            merge.put("keeperRuleId", keeperId);
            merge.put("keeperRelation", keeperRelation);
            merge.put("keeper", groupMergeable ? brief(branchKeeper) : null);
            merge.put("stage", sig.stage());
            merge.put("dimension", sig.dimension());
            merge.put("familySize", familyDrafts.size());
            merge.put("familyRuleIds", familyDrafts.stream().map(Rule::getId).toList());
            merge.put("defaultAction", defaultAction);
            item.put("merge", merge);
        }
    }

    private static boolean isEffectivePublished(Rule rule) {
        return "published".equals(rule.getStatus())
                && Boolean.TRUE.equals(rule.getEnabled())
                && !Boolean.FALSE.equals(rule.getEffective())
                && rule.getMergedInto() == null;
    }

    private static final Comparator<Rule> keeperFirst = (a, b) -> {
        RuleStrictness.Relation relation = RuleStrictness.compare(
                a.getDsl(), a.getReviewRequired(), b.getDsl(), b.getReviewRequired());
        if (relation == RuleStrictness.Relation.STRICTER) return -1;
        if (relation == RuleStrictness.Relation.LOOSER) return 1;
        return Long.compare(idOf(a), idOf(b));
    };

    private static long idOf(Rule rule) {
        return rule.getId() == null ? Long.MAX_VALUE : rule.getId();
    }

    private DraftSig draftSig(Rule rule, Map<Long, Clause> clauseById, Map<Long, Policy> policyById) {
        if (rule == null || rule.getDsl() == null || rule.getDsl().isBlank()) return null;
        Boolean reviewRequired = rule.getReviewRequired();
        if (reviewRequired == null) return null;
        Clause clause = rule.getClauseId() == null ? null : clauseById.get(rule.getClauseId());
        Policy policy = clause == null || clause.getPolicyId() == null
                ? null : policyById.get(clause.getPolicyId());
        String stageText = clause == null ? "" : clauseStageText(clause);
        String dimension = RuleMergeKey.conditionDimension(rule.getDsl());
        if (dimension.isBlank()) return null;
        RuleOverlayPlanner.Layer layer = RuleOverlayPlanner.layerOf(rule, policy);
        return new DraftSig(
                nz(rule.getScenario()),
                nz(rule.getLeaseSegment()),
                RuleMergeKey.stage(stageText),
                RuleMergeKey.scopeDiscriminator(rule.getDsl()),
                dimension,
                reviewRequired,
                layer.tier(),
                layer.ownerCompanyKey());
    }

    /** 条款标题由首句截断而来时，改用未截断首句，避免截断丢失「合同」等阶段关键词。 */
    private static String clauseStageText(Clause clause) {
        String title = clause.getTitle() == null ? "" : clause.getTitle().trim();
        if (title.isBlank()) {
            return clause.getContent() == null ? "" : clause.getContent();
        }
        String full = fullTitle(clause.getContent());
        if (full != null && full.length() > title.length() && full.startsWith(title)) {
            return full;
        }
        return title;
    }

    private static String fullTitle(String content) {
        if (content == null || content.isBlank()) return null;
        String first = content.lines().findFirst().orElse("").trim();
        int cut = first.indexOf('。');
        if (cut > 0) first = first.substring(0, cut);
        return first.isBlank() ? null : first;
    }

    private static Map<String, Object> brief(Rule rule) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rule.getId());
        m.put("code", rule.getCode());
        m.put("name", rule.getName());
        m.put("reviewRequired", rule.getReviewRequired());
        m.put("status", rule.getStatus());
        m.put("effective", rule.getEffective());
        m.put("mergedInto", rule.getMergedInto());
        return m;
    }

    private static Long longValue(Object value) {
        if (value == null) return null;
        if (value instanceof Number n) return n.longValue();
        String s = String.valueOf(value);
        if (s.isBlank() || "null".equals(s)) return null;
        try {
            return Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private record DraftSig(String scenario, String segment, String stage, String scope, String dimension,
                            Boolean reviewRequired, String tier, String ownerCompanyKey) {
        boolean sameFamily(DraftSig other) {
            if (other == null) return false;
            if (!Objects.equals(scenario, other.scenario)) return false;
            if (LeaseSegment.isLease(scenario) && !Objects.equals(segment, other.segment)) return false;
            if (!Objects.equals(stage, other.stage)) return false;
            if (!Objects.equals(scope, other.scope)) return false;
            if (!Objects.equals(reviewRequired, other.reviewRequired)) return false;
            if (!sameLayer(other)) return false;
            return true;
        }

        boolean sameLayer(DraftSig other) {
            if (!Objects.equals(tier, other.tier)) return false;
            if (RuleMergeKey.PUBLIC.equals(tier)) return true;
            return ownerCompanyKey != null && !ownerCompanyKey.isBlank()
                    && Objects.equals(ownerCompanyKey, other.ownerCompanyKey);
        }
    }
}
