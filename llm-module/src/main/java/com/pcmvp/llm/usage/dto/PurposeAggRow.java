package com.pcmvp.llm.usage.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 按 purpose 聚合原始行。 */
@Getter
@Setter
@NoArgsConstructor
public class PurposeAggRow {
    private String purpose;
    private Long tokens;
    private Long calls;
}
