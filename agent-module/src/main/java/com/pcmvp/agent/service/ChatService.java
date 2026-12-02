package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.agent.chat.ChatHit;
import com.pcmvp.agent.chat.ChatProperties;
import com.pcmvp.agent.chat.ChatRecallService;
import com.pcmvp.agent.chat.ChatSource;
import com.pcmvp.agent.chat.ChatTimings;
import com.pcmvp.agent.domain.AgentConversation;
import com.pcmvp.agent.domain.AgentMessage;
import com.pcmvp.llm.DeepSeekClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对话式合规助手（M3）：分片级问答，答案逐句回溯到原文。
 * 检索：有效期 + 知识库权限 + policy_chunk（旧政策回退 clause）+ 关键词打分；
 * 生成：DeepSeek 可用 → 基于编号依据作答；降级 → 引用第一条原文；证据不足 → 直接拒答。
 * 历史会话：按用户隔离，追问时把最近几轮对话（脱敏）拼进提示词理解指代。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /** 拼上下文的历史字符预算（从最新往回累加，超了丢最早的） */
    private static final int HISTORY_BUDGET = 6000;

    /** 追问召回时带上的轮数 */
    private static final int RECENT_TURNS = 6;

    /** 只有明显的指代追问才允许借用上一轮问题，避免把上一轮主题带进新问题 */
    private static final int FOLLOW_UP_MAX_CHARS = 20;

    private static final String NO_HIT_ANSWER =
            "未在政策库中检索到足够依据。请换一个问法，或联系合规部门确认。";

    private static final String SYSTEM_PROMPT =
            "你是政策合规问答助手。只能依据下方编号条款回答，不得编造。\n"
                    + "每个结论句末尾必须标注依据编号，如 [1]；一句最多标注两个编号。\n"
                    + "如果给出的条款不足以回答，直接回答“未在政策库中检索到足够依据”，不要补充外部知识。\n"
                    + "回答末尾不要自行罗列来源。\n"
                    + "结合对话历史理解用户指代；仍只依据给出的条款回答，不得编造。";

    private static final ObjectMapper OM = new ObjectMapper();

    private final ChatRecallService recallService;
    private final ChatProperties chatProps;
    private final DeepSeekClient llm;
    private final ChatHistoryService history;

    public ChatService(ChatRecallService recallService, ChatProperties chatProps,
                       DeepSeekClient llm, ChatHistoryService history) {
        this.recallService = recallService;
        this.chatProps = chatProps;
        this.llm = llm;
        this.history = history;
    }

    /** 一轮对话：conversationId 为空则新建会话；有历史时结合上下文作答 */
    public Map<String, Object> chat(Long userId, Long conversationId, String question) {
        return chat(userId, conversationId, question, false);
    }

    /**
     * 同一轮对话；timingDebug=true 时额外返回分段耗时。
     * <p>计时对象只存在于本次调用内，不跨线程复用。
     */
    public Map<String, Object> chat(Long userId, Long conversationId, String question,
                                    boolean timingDebug) {
        long startedNs = System.nanoTime();
        String q = question == null ? "" : question.trim();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", q);
        if (q.isEmpty()) {
            out.put("answer", "请输入问题");
            out.put("sources", List.of());
            if (timingDebug) {
                out.put("timings", ChatTimings.of(elapsedMs(startedNs), 0, 0, 0, 0, 0,
                        "none", "empty-question", null));
            }
            return out;
        }

        // 1. 定位会话：带 id 必须属于本人，否则 404（不暴露“存在但不属于你”）
        AgentConversation conv;
        if (conversationId != null) {
            conv = history.owned(userId, conversationId);
            if (conv == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
            }
        } else {
            conv = history.create(userId, q);
        }

        // 2. 先取历史（此时不含本轮），再落本轮提问，顺序不能颠倒
        List<AgentMessage> past = history.recent(conv.getId(), RECENT_TURNS);
        history.addUser(conv.getId(), q);
        long afterHistoryNs = System.nanoTime();

        // 3. 召回：当前问题优先；仅当它是明显的指代追问且零命中时，才用上一轮问题兜底。
        // 不能对任意零命中问题都拼历史，否则「上一轮问挂牌、这一轮问处置」会串主题。
        long retrievalStartNs = System.nanoTime();
        ChatRecallService.RecallResult recalled = recallService.recall(userId, q);
        if (recalled.noHit()) {
            String prev = lastUserQuestion(past);
            if (!prev.isEmpty() && isFollowUp(q)) {
                recalled = recallService.recall(userId, prev + " " + q);
            }
        }
        long retrievalEndNs = System.nanoTime();

        // 4. 编号依据 + 上下文预算：sources 与 [n] 必须一一对应
        List<ChatSource> sources = new ArrayList<>();
        StringBuilder ctx = new StringBuilder();
        int budget = Math.max(1000, chatProps.getMaxContextChars());
        for (ChatHit h : recalled.hits()) {
            String block = contextBlock(sources.size() + 1, h);
            if (ctx.length() + block.length() > budget) {
                if (sources.isEmpty()) {
                    block = block.substring(0, Math.max(0, budget)) + "…\n";
                } else {
                    break;
                }
            }
            ctx.append(block);
            sources.add(ChatSource.of(sources.size() + 1, h));
        }
        long contextEndNs = System.nanoTime();

        String mode;
        String answer;
        int latencyMs = 0;

        if (sources.isEmpty()) {
            // 无命中，或命中全部低于阈值/过期/无权限：不调用 LLM，也不暴露“存在但不可见”
            mode = "no-hit";
            answer = NO_HIT_ANSWER;
        } else {
            String prompt = historyPart(past) + "问题：" + q + "\n\n依据条款：\n" + ctx;

            String llmOut = null;
            long t0 = System.nanoTime();
            if (llm.isConfigured()) {
                try {
                    llmOut = llm.chat("chat", SYSTEM_PROMPT, prompt);
                } catch (Exception e) {
                    log.warn("llm chat failed userId={} conversationId={} fallback=demo",
                            userId, conv.getId(), e);
                    llmOut = null;
                }
            }
            latencyMs = (int) Math.round(elapsedMs(t0));

            if (llmOut != null && !llmOut.startsWith("[LLM_UNAVAILABLE]")) {
                mode = "deepseek";
                answer = llmOut;
            } else {
                // 降级也带编号，保证前端 [n] 仍可定位
                mode = "demo-fallback";
                answer = fallbackAnswer(recalled.hits());
            }
        }

        // 5. 落库（降级/拒答也落库），返回体带上会话与消息 id
        long persistenceStartNs = System.nanoTime();
        AgentMessage saved = history.addAssistant(conv.getId(), answer, toJson(sources), mode, latencyMs);
        long persistenceEndNs = System.nanoTime();

        out.put("answer", answer);
        out.put("sources", sources);
        out.put("mode", mode);
        out.put("conversationId", conv.getId());
        out.put("messageId", saved.getId());
        ChatTimings timings = ChatTimings.of(
                elapsedMs(startedNs),
                elapsedMs(startedNs, afterHistoryNs),
                elapsedMs(retrievalStartNs, retrievalEndNs),
                elapsedMs(retrievalEndNs, contextEndNs),
                latencyMs,
                elapsedMs(persistenceStartNs, persistenceEndNs),
                recalled.retrievalMode(), recalled.gateReason(), recalled.timings());
        if (timingDebug) {
            out.put("timings", timings);
            log.info("chat timing userId={} messageId={} timings={}",
                    userId, saved.getId(), timings);
        }
        log.info("chat recall userId={} libs={} policies={} candidates={} hits={} topScore={} "
                        + "retrieval={} mode={} llmLatency={}ms total={}ms",
                userId, recalled.libraryCount(), recalled.policyCount(), recalled.candidateCount(),
                sources.size(), recalled.topScore(), recalled.retrievalMode(), mode, latencyMs,
                timings.chatTotalMs());
        return out;
    }

    private static double elapsedMs(long startNs) {
        return elapsedMs(startNs, System.nanoTime());
    }

    private static double elapsedMs(long startNs, long endNs) {
        return (endNs - startNs) / 1_000_000.0;
    }

    /** 一个引用单位一个块：[1] 《政策》第X条（第n部分/表格）：正文 */
    private String contextBlock(int index, ChatHit h) {
        String title = h.policyTitle() == null ? "" : h.policyTitle();
        return "[" + index + "] 《" + title + "》" + h.label() + "：" + h.content() + "\n";
    }

    private String fallbackAnswer(List<ChatHit> hits) {
        ChatHit top = hits.get(0);
        String title = top.policyTitle() == null ? "" : top.policyTitle();
        return "根据 [1]《" + title + "》" + top.label() + "：" + top.content();
    }

    /** 历史部分：按时间正序，字符预算从最新往回累加，超了丢弃最早的 */
    private String historyPart(List<AgentMessage> past) {
        if (past == null || past.isEmpty()) return "";
        List<String> lines = new ArrayList<>();
        int budget = HISTORY_BUDGET;
        for (int i = past.size() - 1; i >= 0; i--) {
            AgentMessage m = past.get(i);
            String role = "user".equals(m.getRole()) ? "用户" : "助手";
            // 历史里的回答可能带手机号，进模型前必须再过一遍脱敏
            String line = "历史：" + role + "：" + DeepSeekClient.mask(m.getContent());
            if (line.length() > budget) {
                if (budget > 60) {
                    lines.add(0, line.substring(0, budget) + "…");
                }
                break;
            }
            lines.add(0, line);
            budget -= line.length();
        }
        if (lines.isEmpty()) return "";
        return "对话历史：\n" + String.join("\n", lines) + "\n\n";
    }

    /** 最近一条用户提问（用于当前问题零命中时的追问兜底）；没有则返回空串 */
    private String lastUserQuestion(List<AgentMessage> past) {
        if (past == null) return "";
        for (int i = past.size() - 1; i >= 0; i--) {
            if ("user".equals(past.get(i).getRole())) {
                String c = past.get(i).getContent();
                return c == null ? "" : c.trim();
            }
        }
        return "";
    }

    /**
     * 判断是否是“那它的有效期呢”这类依赖上一轮的追问。
     * 只看明显指代词，且限制长度；普通新问题（资产处置应该走什么流程？）不借用历史。
     */
    private boolean isFollowUp(String q) {
        String s = q == null ? "" : q.trim();
        if (s.isEmpty() || s.length() > FOLLOW_UP_MAX_CHARS) {
            return false;
        }
        if (s.startsWith("那")) {
            return true;
        }
        return s.contains("它") || s.contains("这个") || s.contains("该政策")
                || s.contains("该条") || s.contains("该公司") || s.contains("上述")
                || s.contains("前面") || s.contains("刚才");
    }

    private String toJson(List<ChatSource> sources) {
        try {
            return OM.writeValueAsString(sources);
        } catch (Exception e) {
            log.warn("serialize chat sources failed size={}", sources.size(), e);
            return "[]";
        }
    }
}
