package com.pcmvp.agent.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 对话会话：归属用户，标题取首条提问前20字 */
@Getter
@Setter
@NoArgsConstructor
@TableName("agent_conversation")
public class AgentConversation {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;        // 所属用户（sys_user.id）

    private String title;       // 会话标题

    private Integer messageCount;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    private Integer deleted;    // 0 正常 / 1 已删除（手动过滤，不用逻辑删除插件）
}
