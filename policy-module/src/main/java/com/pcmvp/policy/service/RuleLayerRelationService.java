package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.overlay.BaselineComparison;
import com.pcmvp.policy.overlay.RuleOverlayPlanner;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.service.RuleMergeKey;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 治理侧公共基线对照：规则详情查询公司规则与同义务公共规则的关系及“宽于公共底线”异常。
 * 底层口径复用 {@link RuleOverlayPlanner}，与判定叠加同源。
 */
@Service
public class RuleLayerRelationService {

    private final RuleMapper rules;
    private final ClauseMapper clauses;
    private final PolicyMapper policies;
    private final RuleOverlayPlanner planner;

    public RuleLayerRelationService(RuleMapper rules, ClauseMapper clauses, PolicyMapper policies,
                                    RuleOverlayPlanner planner) {
        this.rules = rules;
        this.clauses = clauses;
        this.policies = policies;
        this.planner = planner == null ? new RuleOverlayPlanner() : planner;
    }

    public Map<String, Object> relationOf(Long ruleId) {
        if (ruleId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少规则 ID");
        }
        Rule rule = rules.selectById(ruleId);
        if (rule == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "规则不存在");
        }
        List<Rule> scenarioRules = scenarioRules(rule);
        Map<Long, Clause> clauseById = clauseById(rule, scenarioRules);
        Map<Long, Policy> policyById = policyById(clauseById);
        Clause ownClause = rule.getClauseId() == null ? null : clauseById.get(rule.getClauseId());
        Policy ownPolicy = ownClause == null || ownClause.getPolicyId() == null
                ? null : policyById.get(ownClause.getPolicyId());
        RuleOverlayPlanner.Layer layer = RuleOverlayPlanner.layerOf(rule, ownPolicy);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ruleId", rule.getId());
        out.put("tier", layer.tier());
        out.put("ownerCompanyKey", layer.ownerCompanyKey());

        Map<String, Object> baseline = null;
        String anomaly = null;
        if (RuleMergeKey.COMPANY.equals(layer.tier())) {
            BaselineComparison comparison = planner.compareWithBaseline(rule, scenarioRules,
                    clauseById, policyById);
            if (comparison.hasBaseline()) {
                Rule base = comparison.baselineRule();
                baseline = new LinkedHashMap<>();
                baseline.put("id", base.getId());
                baseline.put("code", base.getCode());
                baseline.put("name", base.getName());
                baseline.put("relation", comparison.relation());
                anomaly = comparison.anomaly();
            }
        }
        out.put("baseline", baseline);
        out.put("anomaly", anomaly);
        return out;
    }

    private List<Rule> scenarioRules(Rule rule) {
        LambdaQueryWrapper<Rule> q = new LambdaQueryWrapper<Rule>()
                .eq(Rule::getStatus, "published")
                .eq(Rule::getEnabled, true)
                .and(w -> w.eq(Rule::getEffective, true).or().isNull(Rule::getEffective))
                .isNull(Rule::getMergedInto);
        if (rule.getScenario() != null && !rule.getScenario().isBlank()) {
            q.eq(Rule::getScenario, rule.getScenario());
        }
        if (LeaseSegment.isLease(rule.getScenario())
                && rule.getLeaseSegment() != null && !rule.getLeaseSegment().isBlank()) {
            q.eq(Rule::getLeaseSegment, rule.getLeaseSegment());
        }
        List<Rule> rows = rules.selectList(q);
        return rows == null ? List.of() : rows;
    }

    private Map<Long, Clause> clauseById(Rule rule, List<Rule> scenarioRules) {
        Set<Long> ids = new HashSet<>();
        if (rule.getClauseId() != null) ids.add(rule.getClauseId());
        for (Rule r : scenarioRules) {
            if (r != null && r.getClauseId() != null) ids.add(r.getClauseId());
        }
        Map<Long, Clause> out = new LinkedHashMap<>();
        if (ids.isEmpty()) return out;
        List<Clause> rows = clauses.selectList(new LambdaQueryWrapper<Clause>().in(Clause::getId, ids));
        if (rows != null) {
            for (Clause clause : rows) out.put(clause.getId(), clause);
        }
        return out;
    }

    private Map<Long, Policy> policyById(Map<Long, Clause> clauseById) {
        Set<Long> ids = new HashSet<>();
        for (Clause clause : clauseById.values()) {
            if (clause != null && clause.getPolicyId() != null) ids.add(clause.getPolicyId());
        }
        Map<Long, Policy> out = new LinkedHashMap<>();
        if (ids.isEmpty()) return out;
        List<Policy> rows = policies.selectList(new LambdaQueryWrapper<Policy>().in(Policy::getId, ids));
        if (rows != null) {
            for (Policy policy : rows) out.put(policy.getId(), policy);
        }
        return out;
    }
}
