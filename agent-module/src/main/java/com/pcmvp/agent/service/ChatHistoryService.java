package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.agent.domain.AgentConversation;
import com.pcmvp.agent.domain.AgentMessage;
import com.pcmvp.agent.mapper.AgentConversationMapper;
import com.pcmvp.agent.mapper.AgentMessageMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 对话历史会话：按用户隔离的会话/消息读写。
 * 删除为软删（deleted=1），所有查询手动过滤 deleted=0。
 * 刻意不加 @Transactional：会话与消息各自独立落库，不占用长连接（中间有 LLM 网络调用）。
 */
@Service
public class ChatHistoryService {

    /** 标题取首问前 20 字 */
    private static final int TITLE_MAX = 20;

    private final AgentConversationMapper conversationMapper;
    private final AgentMessageMapper messageMapper;

    public ChatHistoryService(AgentConversationMapper conversationMapper, AgentMessageMapper messageMapper) {
        this.conversationMapper = conversationMapper;
        this.messageMapper = messageMapper;
    }

    /** 新建会话，title = 首问去换行后的前 20 字 */
    public AgentConversation create(Long userId, String firstQuestion) {
        AgentConversation conv = new AgentConversation();
        conv.setUserId(userId);
        conv.setTitle(titleOf(firstQuestion));
        conv.setMessageCount(0);
        conv.setDeleted(0);
        conversationMapper.insert(conv);
        // 时间戳由数据库默认值生成，回查一次保证返回体完整
        AgentConversation saved = conversationMapper.selectById(conv.getId());
        return saved == null ? conv : saved;
    }

    /** 按 id + userId + deleted=0 查本人会话，查不到返回 null */
    public AgentConversation owned(Long userId, Long conversationId) {
        if (userId == null || conversationId == null) return null;
        return conversationMapper.selectOne(new LambdaQueryWrapper<AgentConversation>()
                .eq(AgentConversation::getId, conversationId)
                .eq(AgentConversation::getUserId, userId)
                .eq(AgentConversation::getDeleted, 0));
    }

    /** 本人会话列表，最近更新在前 */
    public List<AgentConversation> list(Long userId, int limit) {
        return conversationMapper.selectList(new LambdaQueryWrapper<AgentConversation>()
                .eq(AgentConversation::getUserId, userId)
                .eq(AgentConversation::getDeleted, 0)
                .orderByDesc(AgentConversation::getUpdatedAt)
                .orderByDesc(AgentConversation::getId)
                .last("LIMIT " + Math.max(1, limit)));
    }

    /** 会话全部消息（正序） */
    public List<AgentMessage> messages(Long conversationId) {
        return messageMapper.selectList(new LambdaQueryWrapper<AgentMessage>()
                .eq(AgentMessage::getConversationId, conversationId)
                .orderByAsc(AgentMessage::getId));
    }

    /** 落用户提问，会话计数 +1、更新时间置为当前 */
    public AgentMessage addUser(Long conversationId, String content) {
        return addUser(conversationId, content, "chat", null);
    }

    /** 落用户提问（带消息类型与结构化载荷，用于预审表单快照） */
    public AgentMessage addUser(Long conversationId, String content, String kind, String payload) {
        AgentMessage msg = insert(conversationId, "user", content, kind, payload);
        touch(conversationId);
        return msg;
    }

    /** 落助手回答（降级也落库） */
    public AgentMessage addAssistant(Long conversationId, String content, String sourcesJson, String mode, int latencyMs) {
        AgentMessage msg = new AgentMessage();
        msg.setConversationId(conversationId);
        msg.setRole("assistant");
        msg.setContent(content);
        msg.setSources(sourcesJson);
        msg.setKind("chat");
        msg.setMode(mode);
        msg.setLatencyMs(latencyMs);
        messageMapper.insert(msg);
        touch(conversationId);
        return msg;
    }

    /** 落助手事件消息（预审结果卡片等）：不参与后续纯问答上下文拼接 */
    public AgentMessage addAssistantEvent(Long conversationId, String content, String kind, String payload) {
        AgentMessage msg = new AgentMessage();
        msg.setConversationId(conversationId);
        msg.setRole("assistant");
        msg.setContent(content);
        msg.setKind(kind);
        msg.setPayload(payload);
        messageMapper.insert(msg);
        touch(conversationId);
        return msg;
    }

    /** 最近 turns 轮纯问答消息（turns*2 条），返回正序，用于拼上下文 */
    public List<AgentMessage> recent(Long conversationId, int turns) {
        List<AgentMessage> rows = messageMapper.selectList(new LambdaQueryWrapper<AgentMessage>()
                .eq(AgentMessage::getConversationId, conversationId)
                .eq(AgentMessage::getKind, "chat")
                .orderByDesc(AgentMessage::getId)
                .last("LIMIT " + Math.max(1, turns * 2)));
        List<AgentMessage> asc = new ArrayList<>(rows);
        Collections.reverse(asc);
        return asc;
    }

    /** 重命名本人会话；标题为空返回 false */
    public boolean rename(Long userId, Long conversationId, String title) {
        if (title == null || title.isBlank()) return false;
        return conversationMapper.update(null, new LambdaUpdateWrapper<AgentConversation>()
                .eq(AgentConversation::getId, conversationId)
                .eq(AgentConversation::getUserId, userId)
                .eq(AgentConversation::getDeleted, 0)
                .set(AgentConversation::getTitle, title.trim())) > 0;
    }

    /** 软删本人会话 */
    public boolean delete(Long userId, Long conversationId) {
        return conversationMapper.update(null, new LambdaUpdateWrapper<AgentConversation>()
                .eq(AgentConversation::getId, conversationId)
                .eq(AgentConversation::getUserId, userId)
                .eq(AgentConversation::getDeleted, 0)
                .set(AgentConversation::getDeleted, 1)) > 0;
    }

    private AgentMessage insert(Long conversationId, String role, String content,
                                String kind, String payload) {
        AgentMessage msg = new AgentMessage();
        msg.setConversationId(conversationId);
        msg.setRole(role);
        msg.setContent(content);
        msg.setKind(kind == null || kind.isBlank() ? "chat" : kind);
        msg.setPayload(payload);
        messageMapper.insert(msg);
        return msg;
    }

    /** 增量更新计数与更新时间（先查后写会丢更新） */
    private void touch(Long conversationId) {
        conversationMapper.update(null, new LambdaUpdateWrapper<AgentConversation>()
                .eq(AgentConversation::getId, conversationId)
                .setSql("message_count = message_count + 1")
                .setSql("updated_at = NOW()"));
    }

    private String titleOf(String question) {
        String flat = question == null ? "" : question.replaceAll("[\\r\\n]+", " ").trim();
        if (flat.isEmpty()) return "新对话";
        return flat.length() > TITLE_MAX ? flat.substring(0, TITLE_MAX) : flat;
    }
}
