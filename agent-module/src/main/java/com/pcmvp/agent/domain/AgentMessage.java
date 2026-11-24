package com.pcmvp.agent.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 对话消息：user / assistant 两类，sources 存依据条款 JSON 快照 */
@Getter
@Setter
@NoArgsConstructor
@TableName("agent_message")
public class AgentMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long conversationId;

    private String role;        // user / assistant

    private String content;

    private String sources;     // 依据条款 JSON 字符串

    private String mode;        // deepseek / demo-fallback

    private Integer latencyMs;

    private LocalDateTime createdAt;
}
