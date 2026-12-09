package com.pcmvp.policy.structure.semantic;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 按主体、物业、交易和地域过滤政策。
 * 集体企业不会套上市本级政府物业办法。
 */
public final class ApplicabilityResolver {

    private ApplicabilityResolver() {
    }

    public static List<PolicyScope> resolve(ScopeFacts facts, List<PolicyScope> policies) {
        List<PolicyScope> out = new ArrayList<>();
        if (facts == null || policies == null) {
            return out;
        }
        for (PolicyScope policy : policies) {
            if (matches(facts, policy)) {
                out.add(policy);
            }
        }
        return out;
    }

    public static boolean matches(ScopeFacts facts, PolicyScope policy) {
        if (!containsOrEmpty(policy.subjectScope(), facts.subjectType())) {
            return false;
        }
        if (!containsOrEmpty(policy.propertyScope(), facts.propertyType())) {
            return false;
        }
        if (!containsOrEmpty(policy.transactionScope(), facts.transaction())) {
            return false;
        }
        if (!jurisdictionOk(policy, facts.jurisdiction())) {
            return false;
        }
        return dateOk(policy, facts.asOf());
    }

    private static boolean containsOrEmpty(List<String> allowed, String value) {
        if (value == null || value.isBlank()) {
            return true;
        }
        return allowed != null && allowed.contains(value);
    }

    private static boolean jurisdictionOk(PolicyScope policy, String factJurisdiction) {
        if (factJurisdiction == null || factJurisdiction.isBlank()) {
            return true;
        }
        if (policy.covers() != null && !policy.covers().isEmpty()) {
            return policy.covers().contains(factJurisdiction);
        }
        return factJurisdiction.equals(policy.jurisdiction());
    }

    private static boolean dateOk(PolicyScope policy, LocalDate asOf) {
        if (asOf == null) {
            return true;
        }
        if (policy.effectDate() != null && asOf.isBefore(policy.effectDate())) {
            return false;
        }
        return policy.expireDate() == null || !asOf.isAfter(policy.expireDate());
    }
}
