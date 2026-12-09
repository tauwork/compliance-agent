package com.pcmvp.policy.structure.semantic;

import java.util.List;

public record SemanticResult(
        List<RoleAssignment> roles,
        List<NormRecord> norms,
        List<RuleCandidate> rules,
        List<String> gaps
) {
}
