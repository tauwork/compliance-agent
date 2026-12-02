package com.pcmvp.agent.controller;

import com.pcmvp.agent.domain.AgentAnalysis;
import com.pcmvp.agent.domain.AgentConversation;
import com.pcmvp.agent.domain.AgentMessage;
import com.pcmvp.agent.service.AnalyzeService;
import com.pcmvp.agent.service.ChatHistoryService;
import com.pcmvp.agent.service.ChatService;
import com.pcmvp.agent.service.DecomposeService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/** 智能体入口：政策拆解 / 归因分析（人工门禁） / 对话助手（含历史会话） */
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    /** 会话列表最多返回条数 */
    private static final int CONVERSATION_LIMIT = 20;

    private final DecomposeService decomposeService;
    private final AnalyzeService analyzeService;
    private final ChatService chatService;
    private final ChatHistoryService historyService;

    public AgentController(DecomposeService decomposeService, AnalyzeService analyzeService,
                           ChatService chatService, ChatHistoryService historyService) {
        this.decomposeService = decomposeService;
        this.analyzeService = analyzeService;
        this.chatService = chatService;
        this.historyService = historyService;
    }

    /** 触发政策拆解流水线（五步，DeepSeek优先/确定性降级） */
    @PostMapping("/decompose/{policyId}")
    public Map<String, Object> decompose(@PathVariable Long policyId) {
        return decomposeService.decompose(policyId);
    }

    /** 拆解结果人工门禁审批（approved=true → 草稿规则批量发布） */
    @PostMapping("/decompose/{policyId}/approve")
    public Map<String, Object> approveDecompose(@PathVariable Long policyId,
                                                @RequestParam boolean approved,
                                                @RequestParam(required = false) String comment) {
        return decomposeService.approve(policyId, approved, comment);
    }

    /** 风险事件AI归因分析（至人工门禁） */
    @PostMapping("/analyze/{riskEventId}")
    public AgentAnalysis analyze(@PathVariable Long riskEventId) {
        return analyzeService.analyze(riskEventId);
    }

    /** 查询风险事件的分析记录（最新在前） */
    @GetMapping("/analyze")
    public java.util.List<AgentAnalysis> listAnalyze(@RequestParam Long riskEventId) {
        return analyzeService.listByRiskEvent(riskEventId);
    }

    /** 归因审批：approve自动创建工单；reject退回 */
    @PostMapping("/analyze/{analysisId}/approve")
    public Map<String, Object> approveAnalyze(@PathVariable Long analysisId,
                                              @RequestParam boolean approved,
                                              @RequestParam(required = false, defaultValue = "合规管理员") String operator) {
        return analyzeService.approve(analysisId, approved, operator);
    }

    /** 对话式合规助手：问一句答一句，带 conversationId 即为追问（会话按 X-User-Id 隔离） */
    @PostMapping("/chat")
    public Map<String, Object> chat(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                    @RequestHeader(value = "X-Timing-Debug", required = false) String timingDebug,
                                    @RequestBody Map<String, Object> body) {
        Long uid = uid(userId);
        Object q = body.get("question");
        boolean withTimings = "1".equals(timingDebug) || "true".equalsIgnoreCase(timingDebug);
        return chatService.chat(uid, parseId(body.get("conversationId")),
                q == null ? "" : q.toString(), withTimings);
    }

    /** 当前用户的会话列表（最近更新在前，最多 20 条） */
    @GetMapping("/conversations")
    public List<AgentConversation> conversations(@RequestHeader(value = "X-User-Id", required = false) Long userId) {
        return historyService.list(uid(userId), CONVERSATION_LIMIT);
    }

    /** 会话全部消息（正序）；非本人会话一律 404 */
    @GetMapping("/conversations/{id}/messages")
    public List<AgentMessage> messages(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                       @PathVariable Long id) {
        requireOwned(uid(userId), id);
        return historyService.messages(id);
    }

    /** 重命名会话；非本人会话一律 404 */
    @PatchMapping("/conversations/{id}")
    public Map<String, Object> renameConversation(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                                  @PathVariable Long id,
                                                  @RequestBody Map<String, Object> body) {
        Long uid = uid(userId);
        requireOwned(uid, id);
        Object title = body.get("title");
        boolean ok = historyService.rename(uid, id, title == null ? null : title.toString());
        return Map.of("ok", ok);
    }

    /** 删除会话（软删）；非本人会话一律 404 */
    @DeleteMapping("/conversations/{id}")
    public Map<String, Object> deleteConversation(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                                  @PathVariable Long id) {
        Long uid = uid(userId);
        requireOwned(uid, id);
        historyService.delete(uid, id);
        return Map.of("ok", true);
    }

    /** 用户身份只认请求头，缺省按 1 号用户（与前端拦截器一致） */
    private Long uid(Long userId) {
        return userId == null ? 1L : userId;
    }

    /** 越权与不存在同一处理：统一 404，避免暴露“记录存在但不属于你” */
    private void requireOwned(Long userId, Long conversationId) {
        if (historyService.owned(userId, conversationId) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }
    }

    private Long parseId(Object raw) {
        if (raw == null) return null;
        String s = raw.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return Long.valueOf(s);
        } catch (NumberFormatException e) {
            return null; // 解析失败按新会话处理
        }
    }
}
