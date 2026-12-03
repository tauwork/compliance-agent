package com.pcmvp.app.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.agent.service.ChatService;
import com.pcmvp.policy.eval.EvalExperimentService;
import com.pcmvp.policy.eval.EvalRunService;
import com.pcmvp.policy.eval.domain.EvalExperiment;
import com.pcmvp.policy.eval.scoring.Aggregates;
import com.pcmvp.policy.eval.scoring.CaseJudge;
import com.pcmvp.policy.eval.scoring.CaseVerdict;
import com.pcmvp.policy.eval.scoring.ScoringInput;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 评测执行器：把"页面点一下"接成"真跑完 → 报告可审计"。
 *
 * <p><b>为什么放 app-module</b>：policy-module 不依赖 agent-module，只有 app 同时依赖两者；
 * 判分器（CaseJudge / Aggregates）留在 policy-module 保持纯函数，这里只做编排。
 *
 * <p>三条不可退让的口径：
 * <ol>
 *   <li><b>golden 只从 eval_run.golden_snapshot->>'text' 读</b>，绝不读文件路径——V23 铁律；</li>
 *   <li><b>每个 trial 的 overrides18 必须真的传到 ChatService.chat</b>；少传一个键就等于
 *       "配置说 E4、实际跑默认参数"，产出的是假基线；</li>
 *   <li><b>任何异常 fail-closed</b>：trial 标 failed、run 标 failed，不允许静默退化成 completed。</li>
 * </ol>
 *
 * <p>与 run_eval.py 的两处对齐（指令里写得简化，这里按权威脚本实现，详见交付报告的"不一致"清单）：
 * <ul>
 *   <li>{@code q} 含 {@code |} 时是多轮：拆成多个 turn，同一 attempt 内共享 conversationId；</li>
 *   <li>LLM 档强制 repeat=1，只有无 LLM 档吃 experiment.repeat（与 /grid 的耗时估算同源）。</li>
 * </ul>
 */
@Service
public class EvalExecutionService {

    private static final Logger log = LoggerFactory.getLogger(EvalExecutionService.class);

    /** warmup 固定问题；不落 eval_case_result，但仍走 /api/chat（会写会话表）。 */
    public static final String WARMUP_QUESTION = "预热";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EvalRunService evalRunService;
    private final EvalExperimentService experiments;
    private final ChatService chatService;
    private final SearchProperties searchProps;
    private final ExecutorService pool;
    private final ConcurrentHashMap<Long, AtomicBoolean> cancellations = new ConcurrentHashMap<>();

    public EvalExecutionService(JdbcTemplate jdbc, ObjectMapper json, EvalRunService evalRunService,
                                EvalExperimentService experiments, ChatService chatService,
                                SearchProperties searchProps) {
        this.jdbc = jdbc;
        this.json = json;
        this.evalRunService = evalRunService;
        this.experiments = experiments;
        this.chatService = chatService;
        this.searchProps = searchProps;
        ThreadFactory daemon = r -> {
            Thread t = new Thread(r, "eval-exec-" + Thread.currentThread().getId());
            t.setDaemon(true);
            return t;
        };
        this.pool = Executors.newFixedThreadPool(2, daemon);
    }

    @PreDestroy
    public void shutdown() {
        pool.shutdownNow();
    }

    /** 提交后立即返回；执行失败只落 failed 状态并记日志，不把异常丢给 HTTP 线程。 */
    public void executeAsync(long runId) {
        cancellations.put(runId, new AtomicBoolean());
        pool.submit(() -> {
            try {
                execute(runId);
            } catch (Throwable t) {
                // fail-closed：不静默吞掉。日志留栈，DB 留 failed + 原文错误。
                log.error("eval run 执行失败 runId={} err={}", runId, messageOf(t), t);
                try {
                    if (t instanceof CancellationException) {
                        evalRunService.finishRun(runId, "cancelled", null, null);
                    } else {
                        evalRunService.finishRun(runId, "failed", messageOf(t), null);
                    }
                } catch (Exception close) {
                    log.error("eval run 失败收口也失败 runId={} err={}", runId, messageOf(close), close);
                }
            } finally {
                cancellations.remove(runId);
            }
        });
    }

    /** 取消请求：只置标志，真正的收口在执行线程里做（避免两边同时 UPDATE eval_run）。 */
    public boolean cancel(long runId) {
        AtomicBoolean flag = cancellations.get(runId);
        if (flag == null) {
            return false;
        }
        flag.set(true);
        return true;
    }

    // ============================== 主流程 ==============================

    /** 包可见：常驻测试可直接同步调用，避免异步断言引入 sleep。 */
    void execute(long runId) {
        Map<String, Object> run = jdbc.queryForMap("""
                SELECT r.id, r.experiment_id, r.status, r.config_snapshot,
                       r.golden_snapshot->>'text' AS golden_text, r.golden_sha256, r.config_hash
                FROM eval_run r WHERE r.id = ?
                """, runId);
        String status = String.valueOf(run.get("status"));
        if (!"pending".equals(status) && !"running".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "run " + runId + " 已是终态（" + status + "），拒绝重复执行");
        }
        Long experimentId = ((Number) run.get("experiment_id")).longValue();
        EvalExperiment exp = experiments.get(experimentId);

        // 铁律：判分用的 golden 只从快照读。文件路径只属于建单那一刻，之后文件被改也不影响历史 run。
        String goldenText = (String) run.get("golden_text");
        if (goldenText == null || goldenText.isBlank()) {
            throw new IllegalStateException("run " + runId + " 的 eval_run.golden_snapshot->>'text' 为空，拒绝执行");
        }
        List<ScoringInput.GoldenCase> cases = parseGoldenCases(goldenText, exp.getSplitFilter());
        if (cases.isEmpty()) {
            throw new IllegalStateException("golden 快照按 split=" + exp.getSplitFilter()
                    + " 过滤后为 0 题，拒绝执行（空集跑出来的基线是假基线）");
        }

        List<EvalRunService.TrialSpec> specs = evalRunService.expandAxes(experimentId);
        if (specs.isEmpty()) {
            throw new IllegalStateException("网格展开为 0 个 trial，拒绝执行");
        }
        Map<String, Long> trialIds = loadTrialIds(runId);
        List<CaseVerdict> allVerdicts = new ArrayList<>(specs.size() * cases.size());

        for (EvalRunService.TrialSpec spec : specs) {
            checkCancelled(runId);
            Long trialId = trialIds.get(trialKey(spec));
            if (trialId == null) {
                throw new IllegalStateException("trial 行缺失：" + trialKey(spec)
                        + "（expandAxes 与 eval_trial 不一致，页面显示的网格与实跑网格已漂移）");
            }
            SearchParams params = SearchParams.of(searchProps).with(spec.overrides());
            int repeat = spec.llmProviderId() == null ? Math.max(1, exp.getRepeat()) : 1;
            try {
                List<CaseVerdict> verdicts = executeTrial(trialId, spec, params, cases,
                        Math.max(0, exp.getWarmup()), repeat, runId);
                allVerdicts.addAll(verdicts);
                evalRunService.markTrialDone(trialId, trialSummary(verdicts), verdicts.size());
                log.info("eval trial 完成 trialId={} exp={} llm={} cases={}",
                        trialId, spec.experimentLabel(), spec.llmLabel(), verdicts.size());
            } catch (Throwable t) {
                try {
                    evalRunService.markTrialFailed(trialId, Map.of("error", messageOf(t)), 0, messageOf(t));
                } catch (Exception close) {
                    // 收口失败不能盖掉根因：记录后再把原异常抛给 executeAsync
                    log.error("eval trial 失败收口异常 trialId={} err={}", trialId, messageOf(close), close);
                }
                throw t;
            }
        }

        Map<String, Object> scoreSummary = Aggregates.summaryA(allVerdicts);
        // summaryA 的产出必须在 finishRun 的一条 UPDATE 里写进去：eval_run_guard 不接受第二次 UPDATE。
        evalRunService.finishRun(runId, "completed", null, scoreSummary);
        log.info("eval run 完成 runId={} trials={} cases={}", runId, specs.size(), allVerdicts.size());
    }

    /**
     * 跑一个 trial。<b>档位参数就在这里进入 chat</b>：{@code params} 由调用方从
     * {@code spec.overrides()} 构造，不做任何"全局默认值兜底"。
     *
     * <p>{@code runId} 可为 null（测试直接调），此时不检查取消标志。
     */
    public List<CaseVerdict> executeTrial(long trialId, EvalRunService.TrialSpec spec,
                                          SearchParams params, List<ScoringInput.GoldenCase> cases,
                                          int warmup, int repeat, Long runId) {
        evalRunService.markTrialStart(trialId);

        // 无 LLM 档（llmProviderId == null）必须真的不调用模型：只把 LLM 轴展开成空
        // 只能让报告少一格，不能阻止 ChatService 在有 sources 时调用已启用的 DeepSeek。
        // 这里把开关按 trial 显式传下去，普通对话不受影响。
        boolean allowLlm = spec.llmProviderId() != null;

        // warmup 是 trial 级：不同档位走不同分支，run 级 warmup 只热得到第一个 trial。
        for (int i = 0; i < warmup; i++) {
            checkCancelled(runId);
            chatService.chat(EvalRunService.EVAL_USER_ID, null, WARMUP_QUESTION, true, params, allowLlm);
        }

        List<CaseVerdict> out = new ArrayList<>(cases.size());
        int executed = 0;
        for (ScoringInput.GoldenCase c : cases) {
            checkCancelled(runId);
            try {
                List<String> turns = splitFollowup(c.q());
                List<ScoringInput.Observation> runs = new ArrayList<>(Math.max(1, repeat));
                for (int r = 0; r < Math.max(1, repeat); r++) {
                    runs.add(runAttempt(turns, params, runId, allowLlm));
                }
                ScoringInput.Observation primary = primaryOf(runs);
                ScoringInput input = new ScoringInput(c, primary, runs);
                // 判分在这里，且只有这里；saveCaseResult 不判分。
                CaseVerdict verdict = CaseJudge.judge(input);
                evalRunService.saveCaseResult(trialId, input, verdict, primary.answer(), primary.error());
                out.add(verdict);
                executed++;
            } catch (Throwable t) {
                // 单题异常不吞：交给 execute() 统一标 failed（trial 只收口一次，
                // 这里再调 markTrialFailed 会撞 eval_trial_guard 的 running 前置条件）。
                log.error("eval case 执行失败 trialId={} case={} err={}", trialId, c.id(), messageOf(t), t);
                throw t;
            }
        }
        return out;
    }

    /** 一次 attempt = q 拆分后的全部 turn；turn 之间共享 conversationId（多轮题）。 */
    private ScoringInput.Observation runAttempt(List<String> turns, SearchParams params, Long runId,
                                                boolean allowLlm) {
        long startedNs = System.nanoTime();
        List<ScoringInput.Turn> turnResults = new ArrayList<>(turns.size());
        Long conversationId = null;
        Map<String, Object> lastResp = null;
        String error = null;

        for (String turn : turns) {
            checkCancelled(runId);
            long turnStartNs = System.nanoTime();
            try {
                Map<String, Object> resp = chatService.chat(
                        EvalRunService.EVAL_USER_ID, conversationId, turn, true, params, allowLlm);
                Object cid = resp.get("conversationId");
                if (cid instanceof Number n) {
                    conversationId = n.longValue();
                }
                Map<String, Object> timings = timingsOf(resp.get("timings"));
                turnResults.add(new ScoringInput.Turn(
                        turn, "success", elapsedMs(turnStartNs), text(resp.get("mode")),
                        text(timings.get("retrievalMode")), text(timings.get("gateReason")), timings));
                lastResp = resp;
            } catch (RuntimeException e) {
                error = e.getClass().getSimpleName() + ": " + e.getMessage();
                turnResults.add(new ScoringInput.Turn(
                        turn, errorKind(e), elapsedMs(turnStartNs), null, null, null, Map.of()));
                break;
            }
        }

        Map<String, Object> lastTimings = turnResults.isEmpty()
                ? Map.of() : turnResults.get(turnResults.size() - 1).serverTimings();
        String mode = turnResults.isEmpty() ? null : turnResults.get(turnResults.size() - 1).mode();
        String retrievalMode = turnResults.isEmpty() ? null
                : turnResults.get(turnResults.size() - 1).retrievalMode();
        String gateReason = turnResults.isEmpty() ? null
                : turnResults.get(turnResults.size() - 1).gateReason();

        // 与 run_eval.py::_attempt / _norm_attempt 一致：error 题清空 sources 与 answer。
        // CaseJudge 只把 recall_any 等置 false，并不清残值；不在这里兜住，error 题会被残值污染。
        List<ScoringInput.Source> sources = error == null && lastResp != null
                ? sourcesOf(lastResp.get("sources")) : List.of();
        String answer = error == null && lastResp != null ? text(lastResp.get("answer")) : "";
        if (answer == null) {
            answer = "";
        }
        return new ScoringInput.Observation(
                sources, answer, mode, retrievalMode, gateReason,
                lastTimings, elapsedMs(startedNs), turnResults, error);
    }

    // ============================== golden 快照解析 ==============================

    /** 从 golden 原文（不是文件）解析 case 列表，按 split 过滤；split=all 不过滤。 */
    public List<ScoringInput.GoldenCase> parseGoldenCases(String goldenText, String splitFilter) {
        try {
            JsonNode root = json.readTree(goldenText);
            String split = splitFilter == null ? "dev" : splitFilter.toLowerCase(Locale.ROOT);
            List<ScoringInput.GoldenCase> out = new ArrayList<>();
            for (JsonNode n : root.path("cases")) {
                String s = n.path("split").asText("dev");
                if (!"all".equals(split) && !split.equals(s)) {
                    continue;
                }
                out.add(goldenCase(n));
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("解析 eval_run.golden_snapshot 失败", e);
        }
    }

    /** 字段对照与 CaseJudgeParityTest#golden 完全一致，改一处必须改另一处。 */
    private ScoringInput.GoldenCase goldenCase(JsonNode n) {
        return new ScoringInput.GoldenCase(
                text(n, "id"), text(n, "cat"), text(n, "q"), text(n, "expect_action"),
                expects(n.get("expect_sources")), text(n, "clause_key"), strings(n.get("tags")),
                text(n, "split"), objectMap(n.get("expect_fields")), expects(n.get("forbid_sources")),
                strings(n.get("forbid_policy_contains")), bool(n.get("post_fix")),
                text(n, "gap_reason"), text(n, "difficulty"), text(n, "variant"),
                objectMap(n.get("precondition")));
    }

    private List<ScoringInput.Expect> expects(JsonNode n) {
        if (n == null || !n.isArray()) {
            return List.of();
        }
        List<ScoringInput.Expect> out = new ArrayList<>();
        for (JsonNode e : n) {
            out.add(new ScoringInput.Expect(text(e, "policy_contains"), text(e, "clause_no"),
                    expects(e.get("alt"))));
        }
        return out;
    }

    // ============================== 工具 ==============================

    private Map<String, Long> loadTrialIds(long runId) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("""
                SELECT id, experiment_label, llm_label, qa_enabled FROM eval_trial WHERE run_id = ?
                """, runId)) {
            String key = text(r.get("experiment_label")) + "\u0000" + text(r.get("llm_label"))
                    + "\u0000" + r.get("qa_enabled");
            out.put(key, ((Number) r.get("id")).longValue());
        }
        return out;
    }

    private static String trialKey(EvalRunService.TrialSpec s) {
        return s.experimentLabel() + "\u0000" + s.llmLabel() + "\u0000" + s.qaEnabled();
    }

    private static Map<String, Object> trialSummary(List<CaseVerdict> verdicts) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("executedCaseCount", verdicts.size());
        m.put("nError", verdicts.stream().filter(v -> v.error() != null).count());
        return m;
    }

    private void checkCancelled(Long runId) {
        if (runId == null) {
            return;
        }
        AtomicBoolean flag = cancellations.get(runId);
        if (flag != null && flag.get()) {
            throw new CancellationException("eval run 已被取消：" + runId);
        }
    }

    /** run_eval.py::split_followup：'A|B' → ['A','B']；空串不进 turns。 */
    static List<String> splitFollowup(String q) {
        if (q == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String s : q.split("\\|", -1)) {
            if (!s.trim().isEmpty()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private static ScoringInput.Observation primaryOf(List<ScoringInput.Observation> runs) {
        for (int i = runs.size() - 1; i >= 0; i--) {
            if (runs.get(i).error() == null) {
                return runs.get(i);
            }
        }
        return runs.get(runs.size() - 1);
    }

    private static String errorKind(RuntimeException e) {
        String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
        return m.contains("timed out") || m.contains("timeout") ? "timeout" : "error";
    }

    private List<ScoringInput.Source> sourcesOf(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<ScoringInput.Source> out = new ArrayList<>(list.size());
        for (Object o : list) {
            Map<String, Object> m = asMap(o);
            out.add(new ScoringInput.Source(text(m.get("policy")), text(m.get("clauseNo")),
                    text(m.get("content"))));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        Map<String, Object> m = json.convertValue(o, Map.class);
        return m == null ? Map.of() : m;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> timingsOf(Object raw) {
        if (raw == null) {
            return Map.of();
        }
        if (raw instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        Map<String, Object> m = json.convertValue(raw, Map.class);
        return m == null ? Map.of() : m;
    }

    private Map<String, Object> objectMap(JsonNode n) {
        if (n == null || n.isNull()) {
            return null;
        }
        try {
            return json.convertValue(n, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("golden 对象字段解析失败", e);
        }
    }

    private static List<String> strings(JsonNode n) {
        if (n == null || !n.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode e : n) {
            out.add(e.isNull() ? null : e.asText());
        }
        return out;
    }

    private static Boolean bool(JsonNode n) {
        return n == null || !n.isBoolean() ? null : n.booleanValue();
    }

    private static String text(JsonNode n, String key) {
        JsonNode v = n == null ? null : n.get(key);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static String text(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static double elapsedMs(long startNs) {
        return (System.nanoTime() - startNs) / 1_000_000.0;
    }

    private static String messageOf(Throwable t) {
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }
}
