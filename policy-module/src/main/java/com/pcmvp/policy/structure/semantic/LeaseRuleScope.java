package com.pcmvp.policy.structure.semantic;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.rule.domain.Rule;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 预审在主体或地域有值时，只跑适用政策上的规则。
 * 两个都空则保持原样，避免没有范围字段的旧申报被清空。
 */
@Service
public class LeaseRuleScope {

    private final ApplicabilityCatalog catalog;
    private final ClauseMapper clauseMapper;

    public LeaseRuleScope(ApplicabilityCatalog catalog, ClauseMapper clauseMapper) {
        this.catalog = catalog;
        this.clauseMapper = clauseMapper;
    }

    public Decision apply(List<Rule> rules, Map<String, Object> fact) {
        List<Rule> source = rules == null ? List.of() : rules;
        String subject = text(fact, "subject_type");
        String jurisdiction = text(fact, "jurisdiction");
        if (subject.isBlank() && jurisdiction.isBlank()) {
            return new Decision(source, List.of());
        }
        String property = text(fact, "property_scope");
        if (property.isBlank()) {
            property = switch (subject) {
                case "COLLECTIVE_ENTERPRISE" -> "COLLECTIVE_PROPERTY";
                case "GOVERNMENT_UNIT" -> "GOVERNMENT_PROPERTY";
                default -> "";
            };
        }
        List<Long> policyIds = ApplicabilityResolver.resolve(new ScopeFacts(
                        blankToNull(subject), blankToNull(property), "LEASE", blankToNull(jurisdiction), null),
                catalog.policies()).stream().map(PolicyScope::policyId).distinct().sorted().toList();
        Map<Long, Long> clausePolicy = clausePolicies(source);
        return new Decision(keep(source, clausePolicy, Set.copyOf(policyIds)), policyIds);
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

    private static String text(Map<String, Object> fact, String key) {
        if (fact == null || fact.get(key) == null) {
            return "";
        }
        return String.valueOf(fact.get(key)).trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public record Decision(List<Rule> rules, List<Long> policyIds) {
    }
}
