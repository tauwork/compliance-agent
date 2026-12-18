package com.pcmvp.policy.overlay;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.service.RuleMergeKey;
import com.pcmvp.rule.service.RuleStrictness;
import com.pcmvp.rule.service.RuleStrictness.Relation;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 公共/公司规则分层叠加规划器（无状态）。
 *
 * <p>同一义务键（obligationKey）内按条件可比较性划分冲突分支：
 * 严格度更高（STRICTER）或同标准且优先级更高（COMPANY > PUBLIC，id 小）的规则支配其他规则，
 * 未被支配的规则即执行规则（每个分支一条）；公共基线按最严公共规则确定；
 * 宽于公共底线的公司规则被压制，只作为治理异常提示。
 */
@Component
public class RuleOverlayPlanner {

    public List<OverlayUnit> plan(List<Rule> applicableRules,
                                  Map<Long, Clause> clauseById,
                                  Map<Long, Policy> policyById) {
        if (applicableRules == null || applicableRules.isEmpty()) {
            return List.of();
        }
        Map<Long, Clause> clauses = clauseById == null ? Map.of() : clauseById;
        Map<Long, Policy> policies = policyById == null ? Map.of() : policyById;

        Map<String, Layer> layers = new LinkedHashMap<>();
        List<OverlayUnit> legacyUnits = new ArrayList<>();
        Map<String, List<Rule>> groups = new LinkedHashMap<>();
        for (Rule rule : applicableRules) {
            if (rule == null) continue;
            Clause clause = rule.getClauseId() == null ? null : clauses.get(rule.getClauseId());
            Policy policy = clause == null || clause.getPolicyId() == null ? null : policies.get(clause.getPolicyId());
            layers.put(ruleKey(rule), layerOf(rule, policy));
            if (clause == null) {
                legacyUnits.add(legacyUnit(rule, layers.get(ruleKey(rule))));
                continue;
            }
            String key = RuleMergeKey.obligationKey(rule.getScenario(), rule.getLeaseSegment(),
                    stageText(clause), rule.getDsl());
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(rule);
        }

        List<OverlayUnit> units = new ArrayList<>(legacyUnits);
        for (Map.Entry<String, List<Rule>> entry : groups.entrySet()) {
            units.addAll(planGroup(entry.getKey(), entry.getValue(), clauses, policies, layers));
        }
        units.sort(Comparator.comparing((OverlayUnit u) -> codeOf(u.executionRule()),
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(u -> idOf(u.executionRule()))
                .thenComparingInt(u -> RuleMergeKey.COMPANY.equals(layerOf(u.executionRule(), layers)) ? 0 : 1));
        return units;
    }

    private OverlayUnit legacyUnit(Rule rule, Layer layer) {
        String code = codeOf(rule) == null ? "" : codeOf(rule);
        long id = rule.getId() == null ? 0L : rule.getId();
        String key = "legacy|" + id + "|" + code;
        return new OverlayUnit(key, key, rule, layer.tier(), layer.ownerCompanyKey(),
                null, OverlayUnit.NO_BASELINE, List.of(rule), List.of());
    }

    private List<OverlayUnit> planGroup(String obligationKey, List<Rule> group,
                                        Map<Long, Clause> clauses, Map<Long, Policy> policies,
                                        Map<String, Layer> layers) {
        Comparator<Rule> priority = (a, b) -> comparePriority(a, b, layers);

        List<Rule> sorted = new ArrayList<>(group);
        sorted.sort(priority);

        List<Rule> executionRules = new ArrayList<>();
        for (Rule candidate : sorted) {
            boolean dominated = false;
            for (Rule other : sorted) {
                if (sameRule(other, candidate)) continue;
                if (dominates(other, candidate, priority)) {
                    dominated = true;
                    break;
                }
            }
            if (!dominated) executionRules.add(candidate);
        }
        executionRules.sort(priority);

        Map<Rule, List<Rule>> assigned = new LinkedHashMap<>();
        for (Rule exec : executionRules) {
            assigned.put(exec, new ArrayList<>());
        }
        for (Rule rule : sorted) {
            if (containsRule(executionRules, rule)) continue;
            Rule target = bestDominator(rule, executionRules, priority);
            if (target != null) {
                assigned.get(target).add(rule);
            }
        }

        List<OverlayUnit> out = new ArrayList<>();
        for (Rule exec : executionRules) {
            List<Rule> members = new ArrayList<>();
            members.add(exec);
            members.addAll(assigned.getOrDefault(exec, List.of()));
            Layer execLayer = layerOf(exec, layers);

            Rule baseline = chooseBaseline(members, clauses, policies, layers, priority);
            String relation;
            if (baseline == null) {
                relation = OverlayUnit.NO_BASELINE;
            } else if (RuleMergeKey.PUBLIC.equals(execLayer.tier()) && sameRule(exec, baseline)) {
                relation = OverlayUnit.EQUAL;
            } else {
                relation = compare(exec, baseline).name();
            }

            List<SuppressedOverlay> suppressed = new ArrayList<>();
            Set<String> suppressedKeys = new HashSet<>();
            for (Rule member : members) {
                if (sameRule(member, exec)) continue;
                Layer memberLayer = layerOf(member, policyOf(member, clauses, policies));
                if (!RuleMergeKey.COMPANY.equals(memberLayer.tier())) continue;
                if (baseline == null) continue;
                if (compare(member, baseline) != Relation.LOOSER) continue;
                String suppressKey = RuleOverlayPlanner.ruleKey(member);
                if (suppressedKeys.add(suppressKey)) {
                    suppressed.add(new SuppressedOverlay(member, memberLayer.ownerCompanyKey(),
                            Relation.LOOSER.name(), SuppressedOverlay.WIDER_THAN_PUBLIC_BASELINE));
                }
            }
            suppressed.sort(Comparator.comparingLong((SuppressedOverlay s) -> idOf(s.rule()))
                    .thenComparing((SuppressedOverlay s) -> codeOf(s.rule()),
                            Comparator.nullsLast(Comparator.naturalOrder())));

            List<Rule> sourceRules = buildSourceRules(exec, baseline, members, suppressed);
            String branchKey = branchKey(obligationKey, exec);
            out.add(new OverlayUnit(obligationKey, branchKey, exec, execLayer.tier(),
                    execLayer.ownerCompanyKey(), baseline, relation, sourceRules, suppressed));
        }
        return out;
    }

    private List<Rule> buildSourceRules(Rule exec, Rule baseline, List<Rule> members,
                                        List<SuppressedOverlay> suppressed) {
        List<Rule> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        addRule(out, seen, exec);
        if (baseline != null) addRule(out, seen, baseline);
        Set<String> suppressedKeys = new HashSet<>();
        for (SuppressedOverlay overlay : suppressed) suppressedKeys.add(ruleKey(overlay.rule()));
        List<Rule> rest = new ArrayList<>();
        for (Rule member : members) {
            if (sameRule(member, exec)) continue;
            if (baseline != null && sameRule(member, baseline)) continue;
            if (suppressedKeys.contains(ruleKey(member))) continue;
            rest.add(member);
        }
        rest.sort(Comparator.comparingLong(RuleOverlayPlanner::idOf)
                .thenComparing(r -> codeOf(r), Comparator.nullsLast(Comparator.naturalOrder())));
        for (Rule rule : rest) addRule(out, seen, rule);
        return out;
    }

    private static void addRule(List<Rule> out, Set<String> seen, Rule rule) {
        if (rule == null) return;
        if (seen.add(ruleKey(rule))) out.add(rule);
    }

    private Rule chooseBaseline(List<Rule> members, Map<Long, Clause> clauses, Map<Long, Policy> policies,
                                Map<String, Layer> layers, Comparator<Rule> priority) {
        List<Rule> publicMembers = new ArrayList<>();
        for (Rule member : members) {
            Layer layer = layerOf(member, layers);
            if (RuleMergeKey.PUBLIC.equals(layer.tier())) publicMembers.add(member);
        }
        if (publicMembers.isEmpty()) return null;
        List<Rule> undominated = new ArrayList<>();
        for (Rule candidate : publicMembers) {
            boolean dominated = false;
            for (Rule other : publicMembers) {
                if (sameRule(other, candidate)) continue;
                if (dominates(other, candidate, priority)) {
                    dominated = true;
                    break;
                }
            }
            if (!dominated) undominated.add(candidate);
        }
        if (undominated.isEmpty()) undominated.addAll(publicMembers);
        undominated.sort(priority);
        return undominated.get(0);
    }

    /**
     * 对一条公司规则，找同场景/条线/义务下可比较的最严公共基线。
     * 治理侧规则详情与异常标注复用本方法，与判定规划器同源。
     */
    public BaselineComparison compareWithBaseline(Rule companyRule,
                                                  List<Rule> allScenarioRules,
                                                  Map<Long, Clause> clauseById,
                                                  Map<Long, Policy> policyById) {
        if (companyRule == null) return BaselineComparison.none();
        Map<Long, Clause> clauses = clauseById == null ? Map.of() : clauseById;
        Map<Long, Policy> policies = policyById == null ? Map.of() : policyById;
        Clause companyClause = companyRule.getClauseId() == null ? null : clauses.get(companyRule.getClauseId());
        Policy companyPolicy = companyClause == null || companyClause.getPolicyId() == null
                ? null : policies.get(companyClause.getPolicyId());
        Layer companyLayer = layerOf(companyRule, companyPolicy);
        if (!RuleMergeKey.COMPANY.equals(companyLayer.tier()) || companyClause == null) {
            return BaselineComparison.none();
        }
        String obligationKey = RuleMergeKey.obligationKey(companyRule.getScenario(),
                companyRule.getLeaseSegment(), stageText(companyClause), companyRule.getDsl());

        List<Rule> candidates = new ArrayList<>();
        if (allScenarioRules != null) {
            for (Rule candidate : allScenarioRules) {
                if (candidate == null || sameRule(candidate, companyRule)) continue;
                Clause clause = candidate.getClauseId() == null ? null : clauses.get(candidate.getClauseId());
                if (clause == null) continue;
                Policy policy = clause.getPolicyId() == null ? null : policies.get(clause.getPolicyId());
                if (!isPublic(candidate, policy)) continue;
                String key = RuleMergeKey.obligationKey(candidate.getScenario(), candidate.getLeaseSegment(),
                        stageText(clause), candidate.getDsl());
                if (!Objects.equals(obligationKey, key)) continue;
                if (compare(companyRule, candidate) == Relation.INCOMPARABLE) continue;
                candidates.add(candidate);
            }
        }
        if (candidates.isEmpty()) return BaselineComparison.none();

        Comparator<Rule> publicPriority = Comparator.comparingLong(RuleOverlayPlanner::idOf)
                .thenComparing(r -> codeOf(r), Comparator.nullsLast(Comparator.naturalOrder()));
        candidates.sort(publicPriority);
        List<Rule> undominated = new ArrayList<>();
        for (Rule candidate : candidates) {
            boolean dominated = false;
            for (Rule other : candidates) {
                if (sameRule(other, candidate)) continue;
                Relation relation = compare(other, candidate);
                if (relation == Relation.STRICTER
                        || (relation == Relation.EQUAL && publicPriority.compare(other, candidate) < 0)) {
                    dominated = true;
                    break;
                }
            }
            if (!dominated) undominated.add(candidate);
        }
        if (undominated.isEmpty()) undominated.addAll(candidates);
        undominated.sort(publicPriority);
        Rule baseline = undominated.get(0);
        Relation relation = compare(companyRule, baseline);
        String anomaly = relation == Relation.LOOSER
                ? SuppressedOverlay.WIDER_THAN_PUBLIC_BASELINE : null;
        return new BaselineComparison(baseline, relation.name(), anomaly);
    }

    private Rule bestDominator(Rule rule, List<Rule> executionRules, Comparator<Rule> priority) {
        Rule best = null;
        int bestRelationScore = -1;
        for (Rule exec : executionRules) {
            if (sameRule(exec, rule)) continue;
            if (!dominates(exec, rule, priority)) continue;
            Relation relation = compare(exec, rule);
            int score = relation == Relation.STRICTER ? 2 : (relation == Relation.EQUAL ? 1 : 0);
            if (score > bestRelationScore
                    || (score == bestRelationScore && best != null && priority.compare(exec, best) < 0)) {
                best = exec;
                bestRelationScore = score;
            }
        }
        return best;
    }

    private boolean dominates(Rule left, Rule right, Comparator<Rule> priority) {
        Relation relation = compare(left, right);
        if (relation == Relation.STRICTER) return true;
        return relation == Relation.EQUAL && priority.compare(left, right) < 0;
    }

    private Relation compare(Rule left, Rule right) {
        return RuleStrictness.compare(left.getDsl(), left.getReviewRequired(),
                right.getDsl(), right.getReviewRequired());
    }

    /** 优先级：COMPANY > PUBLIC，其次 id 小者优先，code 兜底。 */
    public static int comparePriority(Rule a, Rule b) {
        return comparePriority(a, b, Map.of());
    }

    private static int comparePriority(Rule a, Rule b, Map<String, Layer> layers) {
        boolean ac = RuleMergeKey.COMPANY.equals(layerOf(a, layers).tier());
        boolean bc = RuleMergeKey.COMPANY.equals(layerOf(b, layers).tier());
        if (ac != bc) return ac ? -1 : 1;
        int byId = Long.compare(idOf(a), idOf(b));
        if (byId != 0) return byId;
        return compareNullable(codeOf(a), codeOf(b));
    }

    private static Layer layerOf(Rule rule, Map<String, Layer> layers) {
        Layer layer = layers == null ? null : layers.get(ruleKey(rule));
        return layer != null ? layer : layerOf(rule, (Policy) null);
    }

    public static Layer layerOf(Rule rule, Policy policy) {
        String ruleOwner = trimToNull(rule == null ? null : rule.getOwnerCompanyKey());
        String policyOwner = trimToNull(policy == null ? null : policy.getOwnerCompanyKey());
        String owner = ruleOwner != null ? ruleOwner : policyOwner;
        String rawTier = trimToNull(rule == null ? null : rule.getTier());
        String tier = rawTier != null ? rawTier.toUpperCase(java.util.Locale.ROOT)
                : RuleMergeKey.tier(owner);
        if (RuleMergeKey.PUBLIC.equals(tier)) {
            return new Layer(RuleMergeKey.PUBLIC, null);
        }
        return new Layer(RuleMergeKey.COMPANY, owner);
    }

    private static boolean isPublic(Rule rule, Policy policy) {
        return RuleMergeKey.PUBLIC.equals(layerOf(rule, policy).tier());
    }

    private Policy policyOf(Rule rule, Map<Long, Clause> clauses, Map<Long, Policy> policies) {
        if (rule == null || rule.getClauseId() == null) return null;
        Clause clause = clauses.get(rule.getClauseId());
        if (clause == null || clause.getPolicyId() == null) return null;
        return policies.get(clause.getPolicyId());
    }

    private static String stageText(Clause clause) {
        if (clause == null) return "";
        if (clause.getTitle() != null && !clause.getTitle().isBlank()) return clause.getTitle();
        return clause.getContent() == null ? "" : clause.getContent();
    }

    private static String branchKey(String obligationKey, Rule exec) {
        return RuleMergeKey.branchKey(obligationKey, exec.getDsl(), exec.getReviewRequired());
    }

    private static String ruleKey(Rule rule) {
        if (rule == null) return "";
        if (rule.getId() != null) return "id:" + rule.getId();
        return "code:" + nz(rule.getCode());
    }

    private static boolean sameRule(Rule a, Rule b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.getId() != null && b.getId() != null) return a.getId().equals(b.getId());
        if (a.getId() == null && b.getId() == null && a.getCode() != null && b.getCode() != null) {
            return a.getCode().equals(b.getCode());
        }
        return false;
    }

    private static boolean containsRule(List<Rule> list, Rule rule) {
        for (Rule candidate : list) {
            if (sameRule(candidate, rule)) return true;
        }
        return false;
    }

    private static String codeOf(Rule rule) {
        return rule == null ? null : rule.getCode();
    }

    public static long idOf(Rule rule) {
        return rule == null || rule.getId() == null ? Long.MAX_VALUE : rule.getId();
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static int compareNullable(String a, String b) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;
        return a.compareTo(b);
    }

    public record Layer(String tier, String ownerCompanyKey) {
    }
}
