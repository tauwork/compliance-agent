package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.agent.domain.AgentConversation;
import com.pcmvp.audit.domain.Declaration;
import com.pcmvp.audit.domain.GuaranteeDeclaration;
import com.pcmvp.audit.domain.LeaseDeclaration;
import com.pcmvp.audit.domain.PrecheckOpinion;
import com.pcmvp.audit.review.PrecheckConversationSink;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台预审会话落库：一条用户预审消息（完整表单快照）+ 一条助手预审结果消息（判定视图/命中）。
 * 消息 kind 分别为 precheck_user / precheck_result；纯问答上下文只取 kind=chat。
 */
@Service
public class PrecheckConversationService implements PrecheckConversationSink {

    private final ChatHistoryService history;
    private final ObjectMapper om;

    public PrecheckConversationService(ChatHistoryService history, ObjectMapper om) {
        this.history = history;
        this.om = om;
    }

    @Override
    public Long record(Long userId, Long conversationId, String scenario, String name,
                       Object form, Map<String, Object> out) {
        Long uid = userId == null ? 1L : userId;
        String scenarioName = scenarioName(scenario);
        String summary = "发起" + scenarioName + "预审：" + (name == null ? "" : name.trim());

        AgentConversation conv;
        if (conversationId != null) {
            conv = history.owned(uid, conversationId);
            if (conv == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
            }
        } else {
            conv = history.create(uid, summary);
        }

        Map<String, Object> userPayload = new LinkedHashMap<>();
        userPayload.put("scenario", scenario);
        userPayload.put("form", form);

        Map<String, Object> resultPayload = new LinkedHashMap<>();
        resultPayload.put("scenario", scenario);
        resultPayload.put("form", form);
        resultPayload.put("declNo", declNoOf(out == null ? null : out.get("declaration")));
        Object opinion = out == null ? null : out.get("opinion");
        String result = "PASS";
        Object hits = List.of();
        if (opinion instanceof PrecheckOpinion op) {
            if (op.getResult() != null && !op.getResult().isBlank()) result = op.getResult();
            hits = parseHits(op.getHits());
        }
        resultPayload.put("result", result);
        resultPayload.put("hits", hits);
        resultPayload.put("decisionView", out == null ? null : out.get("decisionView"));

        history.addUser(conv.getId(), summary, "precheck_user", toJson(userPayload));
        history.addAssistantEvent(conv.getId(), "预审意见（" + result + "）", "precheck_result",
                toJson(resultPayload));
        return conv.getId();
    }

    private String toJson(Object value) {
        try {
            return om.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("预审会话快照序列化失败", e);
        }
    }

    private JsonNode parseHits(String raw) {
        if (raw == null || raw.isBlank()) return om.createArrayNode();
        try {
            JsonNode node = om.readTree(raw);
            return node != null && node.isArray() ? node : om.createArrayNode();
        } catch (Exception e) {
            return om.createArrayNode();
        }
    }

    private static String scenarioName(String scenario) {
        if ("asset".equals(scenario)) return "资产处置";
        if ("guarantee".equals(scenario)) return "对外担保";
        if ("lease".equals(scenario)) return "资产租赁";
        return scenario == null ? "" : scenario;
    }

    private static String declNoOf(Object decl) {
        if (decl instanceof Declaration d) return d.getDeclNo();
        if (decl instanceof GuaranteeDeclaration d) return d.getDeclNo();
        if (decl instanceof LeaseDeclaration d) return d.getDeclNo();
        return "";
    }
}
