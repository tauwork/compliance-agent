package com.pcmvp.policy.ingest.model;

/**
 * 片段在原文中的位置。落到 policy_chunk.locator / clause.locator（JSON）。
 * <p>kind 语义：line=行号（md/txt）、paragraph=段落号（docx）、page=页码（pdf/ocr）。
 * 界面展示必须标明类型，不能把行号伪装成页码。
 */
public record DocLocator(
        String kind,
        Integer page,
        Integer line,
        int charStart,
        int charEnd,
        Float confidence,
        String style
) {
}
