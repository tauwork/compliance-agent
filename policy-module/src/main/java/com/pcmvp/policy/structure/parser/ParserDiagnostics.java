package com.pcmvp.policy.structure.parser;

import com.fasterxml.jackson.annotation.JsonProperty;

/** 解析器自检指标；Phase 1 shadow 用于观察碎片、空节点、编号异常。 */
public record ParserDiagnostics(
        @JsonProperty("clause_count") int clauseCount,
        @JsonProperty("node_count") int nodeCount,
        @JsonProperty("edge_count") int edgeCount,
        @JsonProperty("empty_nodes") int emptyNodes,
        @JsonProperty("fragment_nodes") int fragmentNodes,
        @JsonProperty("numbering_errors") int numberingErrors,
        @JsonProperty("parser_version") String parserVersion,
        @JsonProperty("profile_code") String profileCode
) {
}
