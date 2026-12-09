package com.pcmvp.policy.structure.parser;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * 条内结构节点。
 *
 * <p>坐标系：归一化后的 clause.content 半开区间；
 * 不变式：clause.content.substring(charStart, charEnd) == text。
 */
public record DocumentNode(
        @JsonProperty("policy_id") Long policyId,
        @JsonProperty("clause_id") Long clauseId,
        @JsonProperty("clause_key") String clauseKey,
        @JsonProperty("clause_no") String clauseNo,
        @JsonProperty("node_key") String nodeKey,
        @JsonProperty("parent_key") String parentKey,
        @JsonProperty("node_type") String nodeType,
        @JsonProperty("level") int level,
        @JsonProperty("marker") String marker,
        @JsonProperty("marker_seq") Integer markerSeq,
        @JsonProperty("seq") int seq,
        @JsonProperty("char_start") int charStart,
        @JsonProperty("char_end") int charEnd,
        @JsonProperty("text") String text,
        @JsonProperty("edges") List<DocumentEdge> edges
) {
    public static final String PARAGRAPH = "PARAGRAPH";
    public static final String ITEM = "ITEM";
    public static final String SUBITEM = "SUBITEM";
    public static final String SENTENCE = "SENTENCE";
    public static final String TABLE = "TABLE";
    public static final String NOTE = "NOTE";
}
