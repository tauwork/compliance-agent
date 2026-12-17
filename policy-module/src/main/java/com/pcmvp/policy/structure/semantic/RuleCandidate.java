package com.pcmvp.policy.structure.semantic;

import java.util.List;

/** 从 norm 产出的规则候选。PERMISSION 只出 PREDICATE，不出 FACT 命中。 */
public record RuleCandidate(
        String nodeKey,
        String normKey,
        String kind,
        String code,
        String name,
        String field,
        String op,
        String value,
        String predicateCode,
        Boolean reviewRequired,
        List<RuleDsl.Term> terms
) {
    public static final String FACT = "FACT";
    public static final String PREDICATE = "PREDICATE";
    public static final String CHECKLIST = "CHECKLIST";

    public RuleCandidate(String nodeKey, String normKey, String kind, String code, String name,
                         String field, String op, String value, String predicateCode) {
        this(nodeKey, normKey, kind, code, name, field, op, value, predicateCode, null, List.of());
    }
}
