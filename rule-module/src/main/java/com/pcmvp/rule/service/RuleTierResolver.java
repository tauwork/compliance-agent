package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.Rule;

/**
 * 规则层级/归属解析扩展点：rule-module 不依赖 policy-module，
 * 由 policy-module 通过条款→政策查询 owner_company_key 实现。
 */
public interface RuleTierResolver {

    /** 返回规则所属政策的 owner_company_key；公共政策或无归属返回 null。 */
    String ownerCompanyKey(Rule rule);
}
