package com.pcmvp.policy.structure.parser;

import java.util.List;

/** Phase 1 shadow 解析结果；只读，不写 clause_item。 */
public record ShadowParseResult(
        Long policyId,
        List<DocumentNode> nodes,
        ParserDiagnostics diagnostics
) {
}
