package com.pcmvp.policy.ingest.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * 解析出的最小片段。
 * <p>charStart/charEnd 是在整篇归一化文本中的半开区间 [start, end)，由 {@link BlockCollector} 计算，
 * 对位时直接用它换算页码，避免事后二次扫描猜测。
 */
public record DocBlock(
        String text,
        String kind,
        Integer page,
        Integer line,
        String style,
        Float confidence,
        int charStart,
        int charEnd
) {

    public static final String KIND_LINE = "line";
    public static final String KIND_PARAGRAPH = "paragraph";
    public static final String KIND_HEADING = "heading";
    public static final String KIND_PAGE = "page";
    public static final String KIND_TABLE = "table";
    public static final String KIND_PAGE_BREAK = "pageBreak";

    /** 仅供内部判断：不要序列化进 blocks_json，否则会多出一个 "empty" 字段 */
    @JsonIgnore
    public boolean isEmpty() {
        return text == null || text.isEmpty();
    }
}
