package com.pcmvp.llm.usage.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 区间汇总原始行。 */
@Getter
@Setter
@NoArgsConstructor
public class SummaryAggRow {
    private Long totalTokens;
    private Long promptTokens;
    private Long completionTokens;
    private Long callCount;
    private Long successCount;
    /** success 非空的行数：历史行 success 为 NULL，不计入成功率分母。 */
    private Long successRecorded;
    private Long activeUsers;
}
