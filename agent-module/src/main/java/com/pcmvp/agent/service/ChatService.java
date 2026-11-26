package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.agent.domain.AgentConversation;
import com.pcmvp.agent.domain.AgentMessage;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Obligation;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyQa;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.ObligationMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.mapper.PolicyQaMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 对话式合规助手（M3）：条款级问答，答案溯源到原文条号。
 * 检索：MySQL关键词召回（LIKE，MVP简化RAG；向量化进二期）。
 * 召回串以本轮问题为主，仅当本轮零命中时才拼上一轮问题兜底，避免历史覆盖新问题。
 * 生成：DeepSeek可用→基于召回条款组织回答；降级→直接返回条款原文（保证可溯源）。
 * 历史会话：按用户隔离，追问时把最近几轮对话（脱敏）拼进提示词理解指代。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /** 拼上下文的历史字符预算（从最新往回累加，超了丢最早的） */
    private static final int HISTORY_BUDGET = 6000;

    /** 追问召回时带上的轮数 */
    private static final int RECENT_TURNS = 6;

    private static final ObjectMapper OM = new ObjectMapper();

    private final ClauseMapper clauseMapper;
    private final PolicyMapper policyMapper;
    private final ObligationMapper obligationMapper;
    private final PolicyQaMapper qaMapper;
    private final DeepSeekClient llm;
    private final ChatHistoryService history;

    public ChatService(ClauseMapper clauseMapper, PolicyMapper policyMapper,
                       ObligationMapper obligationMapper, PolicyQaMapper qaMapper,
                       DeepSeekClient llm, ChatHistoryService history) {
        this.clauseMapper = clauseMapper;
        this.policyMapper = policyMapper;
        this.obligationMapper = obligationMapper;
        this.qaMapper = qaMapper;
        this.llm = llm;
        this.history = history;
    }

    /** 一轮对话：conversationId 为空则新建会话；有历史时结合上下文作答 */
    public Map<String, Object> chat(Long userId, Long conversationId, String question) {
        String q = question == null ? "" : question.trim();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", q);
        if (q.isEmpty()) {
            out.put("answer", "请输入问题");
            out.put("sources", List.of());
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

        // 3. 召回：当前问题优先；仅当其零命中时，才用上一轮问题兜底（应对「那它的有效期呢」这类指代）。
        // 历史前置拼接会让关键词/2-gram 从历史开头取字，导致本轮新问题被挤出检索串而失效。
        List<Clause> hits = recall(q);
        List<PolicyQa> qaHits = recallQa(q);
        if (hits.isEmpty() && qaHits.isEmpty()) {
            String prev = lastUserQuestion(past);
            if (!prev.isEmpty()) {
                String merged = prev + " " + q;
                hits = recall(merged);
                qaHits = recallQa(merged);
            }
        }

        List<Map<String, String>> sources = new ArrayList<>();
        StringBuilder ctx = new StringBuilder();
        for (Clause c : hits) {
            Policy p = policyMapper.selectById(c.getPolicyId());
            List<Obligation> obs = obligationMapper.selectList(
                    new LambdaQueryWrapper<Obligation>().eq(Obligation::getClauseId, c.getId()));
            String policyTitle = p == null ? "" : p.getTitle();
            sources.add(Map.of("clauseNo", c.getClauseNo(), "policy", policyTitle,
                    "content", c.getContent(),
                    "page", c.getPageNo() == null ? "" : String.valueOf(c.getPageNo())));
            ctx.append("【").append(policyTitle).append(" ").append(c.getClauseNo()).append("】")
                    .append(c.getContent()).append("\n");
            for (Obligation o : obs) {
                ctx.append("（义务：").append(o.getDescription())
                        .append(o.getThreshold() != null && !o.getThreshold().isBlank() ? "；阈值：" + o.getThreshold() : "")
                        .append("）\n");
            }
        }
        for (PolicyQa qa : qaHits) {
            Policy p = policyMapper.selectById(qa.getPolicyId());
            String policyTitle = p == null ? "" : p.getTitle();
            sources.add(Map.of("clauseNo", "问答", "policy", policyTitle, "content", qa.getAnswer()));
            ctx.append("【").append(policyTitle).append(" 问答】问：").append(qa.getQuestion())
                    .append(" 答：").append(qa.getAnswer()).append("\n");
        }

        // 4. 拼提示词：历史（脱敏，预算内）+ 本轮问题 + 召回条款
        String prompt = historyPart(past) + "问题：" + q + "\n\n相关条款：\n" + ctx;

        String answer;
        String mode = "deepseek";
        String llmOut = null;
        long t0 = System.currentTimeMillis();
        if (llm.isConfigured()) {
            try {
                llmOut = llm.chat("chat",
                        "你是政策合规问答助手。仅依据给出的政策条款回答，不得编造；回答末尾不要自行罗列来源。"
                                + "结合对话历史理解用户指代；仍只依据给出的条款回答，不得编造。",
                        prompt);
            } catch (Exception e) {
                log.warn("llm chat failed userId={} conversationId={} fallback=demo", userId, conv.getId(), e);
                llmOut = null;
            }
        }
        int latencyMs = (int) (System.currentTimeMillis() - t0);

        // 5. 降级逻辑不变：LLM 不可用 → 条款原文作答
        if (llmOut != null && !llmOut.startsWith("[LLM_UNAVAILABLE]")) {
            answer = llmOut;
        } else {
            mode = "demo-fallback";
            if (!hits.isEmpty()) {
                Clause top = hits.get(0);
                Policy p = policyMapper.selectById(top.getPolicyId());
                answer = "根据《" + (p == null ? "" : p.getTitle()) + "》" + top.getClauseNo() + "："
                        + top.getContent();
            } else if (!qaHits.isEmpty()) {
                PolicyQa top = qaHits.get(0);
                Policy p = policyMapper.selectById(top.getPolicyId());
                answer = "根据《" + (p == null ? "" : p.getTitle()) + "》问答：" + top.getAnswer();
            } else {
                answer = "未在政策库中检索到相关条款。请换一个问法，或联系合规部门确认。";
            }
        }

        // 6. 落库（降级也落库），返回体带上会话与消息 id
        AgentMessage saved = history.addAssistant(conv.getId(), answer, toJson(sources), mode, latencyMs);

        out.put("answer", answer);
        out.put("sources", sources);
        out.put("mode", mode);
        out.put("conversationId", conv.getId());
        out.put("messageId", saved.getId());
        log.info("chat completed userId={} conversationId={} mode={} sources={} latency={}ms",
                userId, conv.getId(), mode, sources.size(), latencyMs);
        return out;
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

    private String toJson(List<Map<String, String>> sources) {
        try {
            return OM.writeValueAsString(sources);
        } catch (Exception e) {
            log.warn("serialize chat sources failed size={}", sources.size(), e);
            return "[]";
        }
    }

    private List<Clause> recall(String q) {
        // 抽取问题中的关键词做LIKE召回，按命中关键词数排序（多命中优先）
        List<String> keys = new ArrayList<>();
        for (String w : List.of("进场", "挂牌", "评估", "决议", "成交", "转让", "处置", "担保",
                "租赁", "豁免", "批准", "备案", "有效期", "账面价值", "非公开协议", "重新评估", "重新决策",
                "不进场", "免于进场", "交易机构", "产权交易")) {
            if (q.contains(w) && !keys.contains(w)) keys.add(w);
        }
        if (keys.isEmpty()) {
            for (int i = 0; i + 2 <= q.length() && keys.size() < 2; i++) {
                keys.add(q.substring(i, i + 2));
            }
        }
        // 按 id 聚合：每次查询返回的是新对象，若直接用对象做 key，同一条多次命中不会累加。
        Map<Long, Clause> found = new LinkedHashMap<>();
        Map<Long, Integer> score = new LinkedHashMap<>();
        for (String k : keys) {
            for (Clause c : clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                    .eq(Clause::getStatus, "active")
                    .like(Clause::getContent, k).last("LIMIT 20"))) {
                found.putIfAbsent(c.getId(), c);
                score.merge(c.getId(), 1, Integer::sum);
            }
        }
        return score.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(5)
                .map(e -> found.get(e.getKey()))
                .filter(Objects::nonNull)
                .toList();
    }

    private List<PolicyQa> recallQa(String q) {
        List<String> keys = new ArrayList<>();
        for (String w : List.of("进场", "挂牌", "评估", "决议", "担保", "租赁", "有效期", "竞价", "租金", "反担保")) {
            if (q.contains(w)) keys.add(w);
        }
        if (keys.isEmpty() && q.length() >= 2) keys.add(q.substring(0, Math.min(4, q.length())));
        Map<Long, PolicyQa> found = new LinkedHashMap<>();
        Map<Long, Integer> score = new LinkedHashMap<>();
        for (String k : keys) {
            for (PolicyQa qa : qaMapper.selectList(new LambdaQueryWrapper<PolicyQa>()
                    .like(PolicyQa::getQuestion, k).or().like(PolicyQa::getAnswer, k).last("LIMIT 10"))) {
                found.putIfAbsent(qa.getId(), qa);
                score.merge(qa.getId(), 1, Integer::sum);
            }
        }
        return score.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(3)
                .map(e -> found.get(e.getKey()))
                .filter(Objects::nonNull)
                .toList();
    }
}
