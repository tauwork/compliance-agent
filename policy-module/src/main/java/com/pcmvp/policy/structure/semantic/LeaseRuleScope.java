package com.pcmvp.policy.structure.semantic;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.LeaseSegment;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 本单允许执行的规则集 + 在场政策 ID + 企业制度命中证据 + 因适用维度不在场的政策。
 * <p>公共政策（owner_company 为空）一律在场，不过滤；企业制度（owner_company 非空）
 * 只在当事人字号命中时并入允许集，未命中的企业制度一律排除。
 * 政策适用维度（主体 / 地域 / 物业范围）不匹配时政策不在场，原因随判定输出。
 */
@Service
public class LeaseRuleScope {

    private final ClauseMapper clauseMapper;
    private final PolicyMapper policyMapper;
    private final InstitutionScopeResolver institutions;
    private final PolicyApplicability applicability;

    public LeaseRuleScope(ClauseMapper clauseMapper, PolicyMapper policyMapper,
                          InstitutionScopeResolver institutions, PolicyApplicability applicability) {
        this.clauseMapper = clauseMapper;
        this.policyMapper = policyMapper;
        this.institutions = institutions;
        this.applicability = applicability;
    }

    /**
     * @param leaseSegment 本次判定的租赁条线；租赁规则必须与之一致
     */
    public Decision apply(List<Rule> rules, Map<String, Object> fact, String leaseSegment) {
        List<Rule> source = bySegment(rules, leaseSegment);
        Map<Long, Long> clausePolicy = clausePolicies(source);
        Set<Long> referenced = new HashSet<>(clausePolicy.values());
        if (referenced.isEmpty()) {
            return new Decision(source, List.of(), List.of(), List.of());
        }
        List<Policy> policies = policyMapper.selectList(new LambdaQueryWrapper<Policy>()
                .in(Policy::getId, referenced));
        List<Policy> institutionPolicies = new ArrayList<>();
        Set<Long> allowed = new TreeSet<>();
        List<Map<String, Object>> notApplicable = new ArrayList<>();
        for (Policy policy : policies) {
            Optional<PolicyApplicability.Excluded> excluded = applicability.excluded(policy, fact);
            if (excluded.isPresent()) {
                notApplicable.add(excluded.get().toMap());
                continue;
            }
            if (policy.getOwnerCompanyKey() == null || policy.getOwnerCompanyKey().isBlank()) {
                allowed.add(policy.getId());
            } else {
                institutionPolicies.add(policy);
            }
        }
        InstitutionScopeResolver.Result hit = institutions.resolve(
                institutionPolicies, partyNames(fact), partyRoles(fact));
        allowed.addAll(hit.policyIds());
        return new Decision(keep(source, clausePolicy, allowed),
                List.copyOf(allowed), hit.hits(), notApplicable);
    }

    /** 运行期第二道条线过滤：即使审核场景配置串了线，这里也不会放行另一条线的规则。 */
    static List<Rule> bySegment(List<Rule> rules, String leaseSegment) {
        if (rules == null || rules.isEmpty()) {
            return List.of();
        }
        return rules.stream()
                .filter(rule -> !LeaseSegment.isLease(rule.getScenario())
                        || (leaseSegment != null && leaseSegment.equals(rule.getLeaseSegment())))
                .toList();
    }

    static List<Rule> keep(List<Rule> rules, Map<Long, Long> clausePolicy, Set<Long> allowed) {
        List<Rule> kept = new ArrayList<>();
        for (Rule rule : rules) {
            Long policyId = rule.getClauseId() == null ? null : clausePolicy.get(rule.getClauseId());
            if (policyId == null || allowed.contains(policyId)) {
                kept.add(rule);
            }
        }
        return kept;
    }

    private Map<Long, Long> clausePolicies(List<Rule> rules) {
        List<Long> clauseIds = rules.stream().map(Rule::getClauseId).filter(id -> id != null).distinct().toList();
        if (clauseIds.isEmpty()) {
            return Map.of();
        }
        List<Clause> clauses = clauseMapper.selectList(new LambdaQueryWrapper<Clause>().in(Clause::getId, clauseIds));
        Map<Long, Long> out = new LinkedHashMap<>();
        for (Clause clause : clauses) {
            out.put(clause.getId(), clause.getPolicyId());
        }
        return out;
    }

    private static List<String> partyNames(Map<String, Object> fact) {
        return strings(fact, "party_names");
    }

    private static List<String> partyRoles(Map<String, Object> fact) {
        return strings(fact, "party_roles");
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Map<String, Object> fact, String key) {
        if (fact == null || !(fact.get(key) instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (item != null && !String.valueOf(item).isBlank()) {
                out.add(String.valueOf(item).trim());
            }
        }
        return out;
    }

    /** 命中证据复用 {@link InstitutionScopeResolver.Hit}（给判定视图 applicableSystems 用）。 */
    public record Decision(List<Rule> rules, List<Long> policyIds,
                           List<InstitutionScopeResolver.Hit> institutionHits,
                           List<Map<String, Object>> notApplicable) {
    }
}
