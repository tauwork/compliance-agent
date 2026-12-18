package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.Rule;

/** 生成/发布规则时继承所属政策的 tier/owner_company_key。 */
public final class RuleLayerSupport {

    private RuleLayerSupport() {
    }

    public static void inherit(Rule rule, RuleTierResolver resolver) {
        if (rule == null) return;
        String owner = trimToNull(rule.getOwnerCompanyKey());
        if (owner == null && resolver != null) {
            owner = trimToNull(resolver.ownerCompanyKey(rule));
        }
        if (owner != null) {
            rule.setOwnerCompanyKey(owner);
            rule.setTier(RuleMergeKey.COMPANY);
            return;
        }
        rule.setOwnerCompanyKey(null);
        rule.setTier(RuleMergeKey.PUBLIC);
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }
}
