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
import com.pcmvp.policy.search.SearchParams;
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
        return chat(userId, conversationId, question, false, null);
    }

    /**
     * 同一轮对话；timingDebug=true 时额外返回分段耗时。
     * <p>计时对象只存在于本次调用内，不跨线程复用。
     */
    public Map<String, Object> chat(Long userId, Long conversationId, String question,
                                    boolean timingDebug) {
        return chat(userId, conversationId, question, timingDebug, null);
    }

    /**
     * 评测路径：由调用方给定检索参数（18 键全量），并在响应里回显 {@code evalContext}。
     *
     * <p><b>{@code searchParams == null} 时行为与改造前逐位相同</b>：走
     * {@code recallService.recall(userId, q)} 这个 2 参入口，它内部就是
     * {@code SearchParams.of(searchProps)}。零漂移是<b>由构造保证</b>的（同一条代码路径），
     * 不是靠"我记得两边一样"——所以这里刻意不给 {@code ChatService} 注 {@code SearchProperties}。
     *
     * <p>参数非 null 时才走带 params 的入口，并额外输出 {@code evalContext}：
     * 正常用户问一句不该看到 18 个参数，只在评测上下文里给，做法与 {@code timingDebug} 一致。
     *
     * @param searchParams 评测执行器传入的档位参数；普通对话传 {@code null}
     */
    public Map<String, Object> chat(Long userId, Long conversationId, String question,
                                    boolean timingDebug, SearchParams searchParams) {
        return chat(userId, conversationId, question, timingDebug, searchParams, true);
    }

    /**
     * 评测专用入口：显式控制是否允许调用 LLM。
     *
     * <p><b>为什么需要这个开关</b>：评测网格里的"无 LLM 档"（{@code llm_provider_id == null}）
     * 必须真的不调用模型。仅靠实验配置把 LLM 轴展开成空是不够的——{@link ChatService} 原本
     * 只判断 {@code llm.isConfigured()}，只要库里有一个启用的 LLM，无 LLM 档在有 sources 时
     * 仍会发真实请求，产出带 {@code mode=deepseek} 的答案，报告却标成 {@code llm_label=none}。
     * 那既污染基线，也违背"界面没选 LLM = LLM 关"的裁定。
     *
     * <p>{@code allowLlm=false} 时走确定性降级答案（{@code demo-fallback}），
     * 与"LLM 未配置"的路径一致；普通对话仍走上面的 5 参重载（默认 {@code true}），行为不变。
     */
    public Map<String, Object> chat(Long userId, Long conversationId, String question,
                                    boolean timingDebug, SearchParams searchParams, boolean allowLlm) {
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
            if (searchParams != null) {
                out.put("evalContext", evalContext(searchParams, null));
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
        // searchParams == null 时走 2 参入口（内部 SearchParams.of(searchProps)），
        // 保证普通对话与改造前是同一条代码路径；非 null 时才走带 params 的入口。
        ChatRecallService.RecallResult recalled = searchParams == null
                ? recallService.recall(userId, q)
                : recallService.recall(userId, q, searchParams);
        if (recalled.noHit()) {
            String prev = lastUserQuestion(past);
            if (!prev.isEmpty() && isFollowUp(q)) {
                recalled = searchParams == null
                        ? recallService.recall(userId, prev + " " + q)
                        : recallService.recall(userId, prev + " " + q, searchParams);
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
            if (allowLlm && llm.isConfigured()) {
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
        if (searchParams != null) {
            out.put("evalContext", evalContext(searchParams, recalled));
        }
        log.info("chat recall userId={} libs={} policies={} candidates={} hits={} topScore={} "
                        + "retrieval={} mode={} llmLatency={}ms total={}ms",
                userId, recalled.libraryCount(), recalled.policyCount(), recalled.candidateCount(),
                sources.size(), recalled.topScore(), recalled.retrievalMode(), mode, latencyMs,
                timings.chatTotalMs());
        return out;
    }

    /**
     * 评测上下文回显：这一题配置了什么、实际按什么生效、走的是哪条链、门禁说了什么。
     *
     * <p><b>刻意分成 {@code params} 与 {@code resolved} 两段</b>：{@code asMap()} 给的是配置原文，
     * 而 {@code gateMode} 的原文与生效值不是一回事——
     * {@code " SHADOW "} 实际按 {@code shadow} 跑，{@code "bogus"} 实际按 {@code off} 跑。
     * 若把原文塞进一个叫 {@code effectiveParams} 的字段，读的人会认为 {@code bogus} 真的生效了，
     * 而这份数据的读者是审计。名字必须各说各的真话：
     * <ul>
     *   <li>{@code params} = 18 键原文，可复现"当时配的是什么"；</li>
     *   <li>{@code resolved} = 归一化后的实际生效值（全部来自 {@link SearchParams#resolvedView()}）。</li>
     * </ul>
     *
     * <p><b>用 {@link LinkedHashMap} 而不是 {@code Map.of}</b>：{@code retrievalMode} 与
     * {@code gateReason} 都可能为 {@code null}（legacy 分支没有 gate，也没有 hybrid 的 mode 串），
     * {@code Map.of} 遇到 null 会直接抛 NPE —— 那会让"恰好走 legacy 的那一档"在运行期炸掉，
     * 而这一档正是对照组 E1。空问题提前返回时 {@code recalled} 为 null，同样按 null 处理。
     */
    private Map<String, Object> evalContext(SearchParams p, ChatRecallService.RecallResult r) {
        Map<String, Object> ctx = new LinkedHashMap<>();
        // 与 config_snapshot.trials[].effectivePath 同一个来源（都走 p.hybrid()），两处天然一致
        ctx.put("effectivePath", p.hybrid() ? "hybrid" : "legacy");
        ctx.put("params", p.asMap());
        ctx.put("resolved", p.resolvedView());
        ctx.put("retrievalMode", r == null ? null : r.retrievalMode());
        ctx.put("gateReason", r == null ? null : r.gateReason());
        ctx.put("candidateCount", r == null ? 0 : r.candidateCount());
        return ctx;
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
