package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.service.RuleTierResolver;
import org.springframework.stereotype.Component;

/** 规则层级/归属解析：条款→政策（或 rule_source.policy_id 兜底）→policy.owner_company_key。 */
@Component
public class PolicyRuleTierResolver implements RuleTierResolver {

    private final ClauseMapper clauses;
    private final PolicyMapper policies;
    private final RuleSourceMapper sources;

    public PolicyRuleTierResolver(ClauseMapper clauses, PolicyMapper policies, RuleSourceMapper sources) {
        this.clauses = clauses;
        this.policies = policies;
        this.sources = sources;
    }

    @Override
    public String ownerCompanyKey(Rule rule) {
        if (rule == null) return null;
        Policy policy = policyOf(rule);
        if (policy == null) return null;
        String owner = policy.getOwnerCompanyKey();
        return owner == null || owner.isBlank() ? null : owner.trim();
    }

    private Policy policyOf(Rule rule) {
        Long policyId = null;
        if (rule.getClauseId() != null && clauses != null) {
            Clause clause = clauses.selectById(rule.getClauseId());
            if (clause != null) policyId = clause.getPolicyId();
        }
        if (policyId == null && rule.getId() != null && sources != null) {
            try {
                var rows = sources.selectList(new LambdaQueryWrapper<RuleSource>()
                        .eq(RuleSource::getRuleId, rule.getId())
                        .orderByAsc(RuleSource::getId));
                if (rows != null) {
                    for (RuleSource source : rows) {
                        if (source != null && source.getPolicyId() != null) {
                            policyId = source.getPolicyId();
                            break;
                        }
                    }
                }
            } catch (RuntimeException ignore) {
                // 查询失败时保持无归属，由规则已有 tier/owner 兜底
            }
        }
        if (policyId == null || policies == null) return null;
        return policies.selectById(policyId);
    }
}
