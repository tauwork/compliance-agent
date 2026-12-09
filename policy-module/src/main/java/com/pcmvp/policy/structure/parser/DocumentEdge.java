package com.pcmvp.policy.structure.parser;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 文内引用/但书/例外/定义边。
 *
 * <p>REFERENCE / PROVISO 只作为边存在，不生成 document_node。
 */
public record DocumentEdge(
        @JsonProperty("edge_type") String edgeType,
        @JsonProperty("target_text") String targetText,
        @JsonProperty("from_char_start") int fromCharStart,
        @JsonProperty("from_char_end") int fromCharEnd,
        @JsonProperty("to_node_key") String toNodeKey,
        @JsonProperty("status") String status
) {
    public static final String REFERENCE = "REFERENCE";
    public static final String PROVISO = "PROVISO";
    public static final String EXCEPTION = "EXCEPTION";
    public static final String DEFINITION = "DEFINITION";
    public static final String RESOLVED = "RESOLVED";
    public static final String UNRESOLVED = "UNRESOLVED";
}
