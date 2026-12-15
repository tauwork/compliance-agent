package com.pcmvp.audit.review;

import java.util.Map;

/**
 * 预审提交后把本轮表单快照与预审结果写入 AI 工作台会话历史。
 * 实现放在 agent-module，避免 audit 模块反向依赖 agent 模块。
 * 返回落库后的会话 id；未实现时由调用方忽略。
 */
public interface PrecheckConversationSink {

    Long record(Long userId, Long conversationId, String scenario, String name,
                Object form, Map<String, Object> out);
}
