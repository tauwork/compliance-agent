package com.pcmvp.policy.structure.model;

import java.util.List;

/**
 * 一篇政策的结构解析结果：纯数据，不落库。
 * <p>structureMode 取值 ARTICLE / ITEM / PARAGRAPH / FALLBACK。
 */
public record StructuredDocument(
        String structureMode,
        List<ClauseUnit> clauses,
        List<ChunkUnit> chunks,
        List<String> warnings
) {
}
