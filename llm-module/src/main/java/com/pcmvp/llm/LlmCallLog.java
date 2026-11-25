package com.pcmvp.llm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** LLM调用留痕：脱敏后入参、响应、时延、真实 usage token、发起用户与成功标记。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("llm_call_log")
public class LlmCallLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String model;

    private String purpose;   // decompose/analyze/chat

    private String promptMasked;

    private String response;

    private Long latencyMs;

    private LocalDateTime createdAt;

    /** 输入token；NULL=改造前未采集 / usage解析失败，0=真实采集到0 */
    private Integer promptTokens;

    /** 输出token；NULL=改造前未采集 / usage解析失败，0=真实采集到0 */
    private Integer completionTokens;

    /** 合计token；NULL=改造前未采集 / usage解析失败，0=真实采集到0 */
    private Integer totalTokens;

    /** 发起调用的用户ID；NULL=改造前未采集 / 无用户上下文（如系统触发） */
    private Long userId;

    /** 1成功 0失败 NULL=未记录 */
    private Integer success;
}
