package com.pcmvp.llm.usage.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

/** 按日聚合原始行：token 侧只统计 prompt_tokens IS NOT NULL 的行；calls 含历史。 */
@Getter
@Setter
@NoArgsConstructor
public class DailyAggRow {
    private LocalDate day;
    private Long calls;
    private Long tokens;
    private Long promptTokens;
    private Long completionTokens;
}
