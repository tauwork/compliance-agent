package com.pcmvp.policy.structure.model;

/**
 * 分片：检索单位。
 * <p>条款片通过 clauseKey 指回条款；非条款块（章节/表格/前言/段落）clauseKey 为空。
 * <p>citable=false 的块（章节标题）只做路径与上下文，不参与检索/生成问答。
 */
public record ChunkUnit(
        String chunkKey,
        String clauseKey,
        String clauseNo,
        String unitType,      // clause/chapter/section/table/preamble/paragraph
        int partNo,
        String heading,
        String content,
        int charCount,
        String path,
        int charStart,
        int charEnd,
        Integer page,
        Integer line,
        String locator,
        String contentHash,
        boolean citable
) {
}
