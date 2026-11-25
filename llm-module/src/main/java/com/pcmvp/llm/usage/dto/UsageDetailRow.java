package com.pcmvp.llm.usage.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 明细行：只暴露看板需要的字段，绝不返回 prompt_masked / response 原文。 */
@Getter
@Setter
@NoArgsConstructor
public class UsageDetailRow {
    private Long id;
    private LocalDateTime createdAt;
    private Long userId;
    private String purpose;
    private String model;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer totalTokens;
    private Long latencyMs;
    private Integer success;
}
