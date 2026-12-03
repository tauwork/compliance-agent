package com.pcmvp.policy.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.eval.domain.EvalExperiment;
import com.pcmvp.policy.eval.domain.EvalTier;
import com.pcmvp.policy.eval.scoring.CaseVerdict;
import com.pcmvp.policy.eval.scoring.ScoringInput;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 评测 run 的生命周期（建单 / 展开网格 / trial 推进 / 收口 / 明细摘要）。
 *
 * <p><b>不碰检索调用</b>：不引用 HybridRecallService / ChatRecallService。<b>唯一的例外</b>是
 * {@link SearchParams}——只用来调 {@code hybrid()} 判定 {@code config_snapshot.effectivePath}，
 * 不发任何检索请求。判据必须复用同一个实现，见 {@code configSnapshot} 里的注释。
 * 这个类只负责"状态与数据"，执行器接线时由上层调用 {@link #expandGrid} 拿参数、
 * 逐 trial 调 {@link #markTrialStart} / {@link #markTrialDone}，最后 {@link #finishRun}。
 *
 * <p>三条来自 DB 触发器与只读红线的硬约束（改这个类之前先读 V21 的函数体）：
 * <ol>
 *   <li>{@code eval_run_guard}：run 一旦进入终态，除 voided 三列外**任何列都不能再改**。
 *       所以 {@link #finishRun} 必须用**一条** UPDATE 同时写 status / 计数 / summary，
 *       拆成两次第二条一定会被拒。</li>
 *   <li>{@code eval_trial_guard}：trial 只有 pending / running 可改，终态后禁止 UPDATE；
 *       所以 {@link #markTrialDone} 的 WHERE 必须带 {@code status = 'running'}，
 *       靠影响行数判断"是不是重复收口"。</li>
 *   <li>{@code eval_case_result} 只插不改，所以逐题明细一旦写入就不可修正，
 *       任何"重跑覆盖"都必须新建 run。</li>
 * </ol>
 */
@Service
public class EvalRunService {

    private static final Logger log = LoggerFactory.getLogger(EvalRunService.class);

    /** 评测账号固定 9001（V21 的 ck_eval_run_eval_user 要求 >= 9000）。 */
    public static final long EVAL_USER_ID = 9001L;

    /** 判分器版本。口径升级必须换版本，否则同一 config_hash 下的两次 run 无法分辨。 */
    public static final String SCORE_VERSION = "java-casejudge-1.0";

    /** llm_label 的"无 LLM"取值：用 ASCII 常量而不是中文，避免跨脚本解析与索引值受编码影响。 */
    public static final String LLM_LABEL_NONE = "none";

    public static final String LLM_DISPLAY_NONE = "无 LLM";

    private static final int SCHEMA_VERSION = 1;

    private static final Set<String> RUN_TERMINAL = Set.of("completed", "failed", "cancelled");
    private static final Set<String> TRIAL_TERMINAL = Set.of("completed", "failed", "skipped");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EvalTierService tiers;
    private final EvalExperimentService experiments;
    private final EvalGoldenSet goldens;
    private final ObjectProvider<EvalAuditHook> auditHook;
    /** 18 键的基线（环境值）。只用于把 trial 的 overrides 还原成完整 SearchParams，不参与检索调用。 */
    private final SearchProperties searchProps;

    /**
     * legacy 路径下"不参与生效"的键 = 18 键去掉 {@code mode}。
     *
     * <p>从 {@link EvalTierService#ALLOWED_ORDER} 推导而不是硬编码字面量：将来加第 19 个键，
     * 这里自动跟上。硬编码的后果是配置快照永远漏报新键，而"漏报"在审计场景里等于说谎。
     *
     * <p>注意 {@code rerankEnabled} 也在其中 —— legacy 分支是关键词 LIKE 打分，根本没有 rerank
     * 这一步。有人会凭直觉认为"rerankEnabled=false 是我主动关的、应该算生效"，但在这条链上
     * 它是 on 还是 off 都一样不执行。
     */
    private static final List<String> LEGACY_INACTIVE_KEYS = EvalTierService.ALLOWED_ORDER.stream()
            .filter(k -> !"mode".equals(k))
            .toList();

    public EvalRunService(JdbcTemplate jdbc, ObjectMapper json, EvalTierService tiers,
                          EvalExperimentService experiments, EvalGoldenSet goldens,
                          ObjectProvider<EvalAuditHook> auditHook, SearchProperties searchProps) {
        this.jdbc = jdbc;
        this.json = json;
        this.tiers = tiers;
        this.experiments = experiments;
        this.goldens = goldens;
        this.auditHook = auditHook;
        this.searchProps = searchProps;
    }

    // ============================== 数据结构 ==============================

    /**
     * 网格中的一个组合。
     *
     * @param experimentLabel 档位 code（写入 eval_trial.experiment_label）
     * @param llmLabel        写入 eval_trial.llm_label：{@code 'none'} 或 provider 名称
     * @param llmDisplayLabel 给页面看的：{@code 无 LLM} 或 provider 名称
     * @param llmProviderId   null = 无 LLM 档
     * @param overrides       <b>18 键全量</b>（resolveEffective 的产出），不是 tier 的半个 map
     * @param caseCount       本次 split 的题数；{@link #expandAxes} 返回 null
     */
    public record TrialSpec(String experimentLabel, String tierName, int tierSortOrder,
                            String llmLabel, String llmDisplayLabel, Long llmProviderId,
                            boolean qaEnabled, Map<String, Object> overrides,
                            Integer caseCount, String trialConfigHash) {
    }

    /** 建单时由执行器提供的复现指纹（golden 版本与 sha 由本服务自己从文件算，不接受外部传入）。 */
    public record RunFingerprints(String gitCommit, Boolean gitDirty, String imageDigest,
                                  String dataSnapshotSha, String envHash, String sourceHash) {
    }

    public record CreatedRun(long runId, String configHash, String goldenVersion, String goldenSha256,
                             int plannedTrialCount, int plannedCaseCount, List<Long> trialIds) {
    }

    // ============================== 网格展开 ==============================

    /**
     * 只展开轴（不读 golden），{@code caseCount} 为 null。给"页面预览"这类允许降级的场景用。
     *
     * <p><b>这是 trial 轴展开的唯一实现</b>：执行器用它决定实跑哪些 trial，
     * {@code EvalController#grid} 也用它生成页面预览（再从 {@link TrialSpec} 聚合 tiers/llms）。
     * 两边不再各算一份笛卡尔积——"页面显示 12 个 trial、实际跑 10 个"的漂移源已被删除。
     */
    public List<TrialSpec> expandAxes(Long experimentId) {
        return expand(experiments.get(experimentId), null);
    }

    /**
     * 展开成可执行的 trial 列表：档位 × LLM 维度 × QA（单选）。
     * <p>golden 读不到直接抛异常——建 run 需要 {@code planned_case_count}，
     * 猜一个题数会让 {@code ck_eval_run_counts} 的事后核对彻底失去意义。
     */
    public List<TrialSpec> expandGrid(Long experimentId) {
        EvalExperiment exp = experiments.get(experimentId);
        EvalGoldenSet.Snapshot g = goldens.require();
        Integer caseCount = caseCountOf(g, exp);
        return expand(exp, caseCount);
    }

    private List<TrialSpec> expand(EvalExperiment exp, Integer caseCount) {
        // 档位轴：NULL = 全部已启用（动态查库），显式则按声明顺序（resolveTiers 已重排）
        List<EvalTier> tierList = experiments.resolveTiers(exp);

        // LLM 轴：先"无 LLM"，再按 id 声明顺序；NULL = 全部 LLM
        List<LlmCell> llmCells = llmAxis(exp);
        if (tierList.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "没有可用的档位，网格为空（档位可能全部停用）");
        }
        if (llmCells.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "LLM 维度为空且 include_no_llm=false，网格为空");
        }

        boolean qa = exp.isQaEnabled();
        List<TrialSpec> specs = new ArrayList<>(tierList.size() * llmCells.size());
        for (EvalTier t : tierList) {
            Map<String, Object> effective = tiers.resolveEffective(t.getOverrides());
            for (LlmCell cell : llmCells) {
                Map<String, Object> cellCfg = new LinkedHashMap<>();
                cellCfg.put("experimentLabel", t.getCode());
                cellCfg.put("llmLabel", cell.label());
                cellCfg.put("llmProviderId", cell.providerId());
                cellCfg.put("qaEnabled", qa);
                cellCfg.put("overrides", effective);
                specs.add(new TrialSpec(t.getCode(), t.getName(), t.getSortOrder(),
                        cell.label(), cell.displayLabel(), cell.providerId(), qa,
                        effective, caseCount, sha256(canonicalJson(cellCfg))));
            }
        }
        return specs;
    }

    /** LLM 维度项。 */
    private record LlmCell(Long providerId, String label, String displayLabel) {
    }

    /**
     * LLM 轴，三态：
     * <ul>
     *   <li>{@code llm_provider_ids == null}：查库取全部 enabled LLM（旧行为）；</li>
     *   <li>{@code llm_provider_ids.isEmpty()}：<b>不查库</b>，LLM 轴为空；</li>
     *   <li>非空：按声明顺序去重查指定模型，并校验 id 是否还在。</li>
     * </ul>
     * <p>无 LLM 格只由 {@code include_no_llm} 决定，这里<b>不隐式补格</b>——
     * 补了会让"零个 LLM"和"全部 LLM"以外的第三种意图无法表达。
     */
    private List<LlmCell> llmAxis(EvalExperiment exp) {
        List<LlmCell> cells = new ArrayList<>();
        if (exp.isIncludeNoLlm()) {
            cells.add(new LlmCell(null, LLM_LABEL_NONE, LLM_DISPLAY_NONE));
        }
        List<Map<String, Object>> rows;
        List<Long> configured = exp.getLlmProviderIds();
        if (configured != null && configured.isEmpty()) {
            rows = List.of(); // 明确零个 LLM，一条 SQL 都不发
        } else if (configured == null) {
            rows = jdbc.queryForList("""
                    SELECT id, name FROM sys_model_provider
                    WHERE enabled AND upper(trim(model_type)) = 'LLM'
                    ORDER BY is_default DESC, id
                    """);
        } else {
            LinkedHashSet<Long> ids = new LinkedHashSet<>(configured);
            rows = jdbc.queryForList("""
                    SELECT id, name FROM sys_model_provider WHERE id = ANY (?::bigint[]) ORDER BY id
                    """, longArray(new ArrayList<>(ids)));
            // 保持"声明顺序"：上面的 ORDER BY id 只是稳定输出，顺序以 ids 为准
            Map<Long, String> nameById = new LinkedHashMap<>();
            for (Map<String, Object> r : rows) {
                nameById.put(((Number) r.get("id")).longValue(), String.valueOf(r.get("name")));
            }
            List<String> missing = new ArrayList<>();
            rows = new ArrayList<>();
            for (Long id : ids) {
                String name = nameById.get(id);
                if (name == null) {
                    missing.add(String.valueOf(id));
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", id);
                m.put("name", name);
                rows.add(m);
            }
            if (!missing.isEmpty()) {
                // 保存时校验过，这里再挡一次：模型配置可能在两次 run 之间被删
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "实验引用的模型配置不存在：" + String.join("、", missing)
                                + "；请修改实验配置后重试（不接受静默少跑一格）");
            }
        }
        for (Map<String, Object> r : rows) {
            Long id = ((Number) r.get("id")).longValue();
            String name = String.valueOf(r.get("name"));
            cells.add(new LlmCell(id, truncate(name, 64), name));
        }
        return cells;
    }

    // ============================== 建单 ==============================

    /**
     * 建 run + 落 trial 行（status=pending）。整个方法一个事务：要么 run 与全部 trial 都在，
     * 要么都不在——半个网格的 run 比没有 run 更坏（它会显示"计划 12 个，只有 5 行"）。
     *
     * <p>{@code golden_sha256} 必填，由本方法从 golden 文件实测计算；读不到就抛异常不建单。
     *
     * <p>{@code wrote_conversation} 固定 {@code true}：只要走 /api/chat，每答一题就会写
     * {@code agent_conversation} / {@code agent_message}。评测的"只读"指的是
     * <b>不改政策库、规则库等业务主数据</b>，而不是"不写任何表"——它只写评测账号 9001
     * 自己的会话记录。这个区别必须写在这里，否则后来人会拿 {@code wrote_conversation=false}
     * 当"评测完全无副作用"的证据。
     */
    @Transactional
    public CreatedRun createRun(Long experimentId, Long operatorId, RunFingerprints fp) {
        EvalExperiment exp = experiments.get(experimentId);
        EvalGoldenSet.Snapshot g = goldens.require();
        Integer caseCount = caseCountOf(g, exp);
        List<TrialSpec> specs = expand(exp, caseCount);
        if (specs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "网格展开为 0 个 trial，拒绝建单");
        }

        String split = exp.getSplitFilter();
        Map<String, Object> snapshot = configSnapshot(exp, g, caseCount, specs);
        // golden 快照与指纹同源校验（重算 text 的 sha256 与 g.sha256() 比对，不等就抛）在
        // snapshotPayload() 里做——那一列是 NOT NULL，且 DB 侧还有
        // ck_eval_run_golden_snapshot_integrity 兜底，不允许"指纹写 A、快照是 B"。
        Map<String, Object> goldenSnapshot = g.snapshotPayload();
        String configHash = configHash(exp, caseCount, specs);
        RunFingerprints f = fp == null ? new RunFingerprints(null, null, null, null, null, null) : fp;

        int plannedCaseCount = Math.multiplyExact(specs.size(), caseCount);
        // wrote_conversation 恒为 true，不是 false：
        //   只要执行器走 /api/chat，ChatService 每答一题就 addUser(:107) + addAssistant(:176)
        //   写 agent_conversation / agent_message（不是只有 warmup 才写）。
        //   按默认 12 trial 网格（dev 60 题、repeat 3、warmup 3）算：
        //     无 LLM 档 6 trial × 60 题 × 3 = 1080 次
        //     LLM 档   6 trial × 60 题 × 1 =  360 次（LLM 强制 repeat=1）
        //     warmup   12 trial × 3       =   36 次
        //   合计 1476 次 /api/chat 调用，每次都落会话行。任何人不能把它标成 false。
        //   这一列是"只读红线"的自我声明，写 false 就是审计说谎——比难看严重得多。
        //   真正的红线是：不改政策库/规则库等业务主数据，只写评测账号 9001 自己的会话记录。
        boolean wroteConversation = true;

        Long runId;
        try {
            runId = jdbc.queryForObject("""
                    INSERT INTO eval_run
                      (experiment_id, operator_id, eval_user_id, wrote_conversation, status,
                       git_commit, git_dirty, image_digest, golden_version, golden_sha256, data_snapshot_sha,
                       config_hash, env_hash, source_hash, config_snapshot, golden_snapshot,
                       planned_trial_count, trial_count, planned_case_count)
                    VALUES (?, ?, ?, ?, 'pending',
                            ?, ?, ?, ?, ?, ?,
                            ?, ?, ?, ?::jsonb, ?::jsonb,
                            ?, 0, ?)
                    RETURNING id
                    """, Long.class,
                    experimentId, operatorId, EVAL_USER_ID, wroteConversation,
                    truncate(f.gitCommit(), 64), f.gitDirty(), truncate(f.imageDigest(), 128),
                    truncate(g.version(), 32), g.sha256(), truncate(f.dataSnapshotSha(), 64),
                    configHash, truncate(f.envHash(), 64), truncate(f.sourceHash(), 64), toJson(snapshot),
                    toJson(goldenSnapshot),
                    specs.size(), plannedCaseCount);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "建单失败（约束不满足）：" + e.getMostSpecificCause().getMessage(), e);
        }

        List<Long> trialIds = new ArrayList<>(specs.size());
        for (TrialSpec s : specs) {
            Long trialId = jdbc.queryForObject("""
                    INSERT INTO eval_trial
                      (run_id, experiment_label, llm_label, llm_provider_id, qa_enabled,
                       status, trial_config_hash, planned_case_count, executed_case_count)
                    VALUES (?, ?, ?, ?, ?, 'pending', ?, ?, 0)
                    RETURNING id
                    """, Long.class,
                    runId, s.experimentLabel(), s.llmLabel(), s.llmProviderId(), s.qaEnabled(),
                    s.trialConfigHash(), caseCount);
            trialIds.add(trialId);
        }
        log.info("eval_run 建单 runId={} experimentId={} trials={} cases/trial={} split={} configHash={}",
                runId, experimentId, specs.size(), caseCount, split, configHash);
        return new CreatedRun(runId, configHash, g.version(), g.sha256(), specs.size(), plannedCaseCount, trialIds);
    }

    // ============================== trial 推进 ==============================

    /** 置 running。只有 pending 能被推进，重复调用返回 409（不静默成功）。 */
    public void markTrialStart(Long trialId) {
        assertRunNotTerminal(trialId);
        int n = jdbc.update("""
                UPDATE eval_trial SET status = 'running', started_at = now()
                WHERE id = ? AND status = 'pending'
                """, trialId);
        if (n == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "trial " + trialId + " 不是 pending（可能已开跑或已收口），拒绝重复推进");
        }
    }

    /** 正常收口：running → completed。{@code executedCaseCount} 不超过 planned。 */
    public void markTrialDone(Long trialId, Map<String, Object> summary, int executedCaseCount) {
        closeTrial(trialId, "completed", summary, executedCaseCount, null);
    }

    /** 异常收口：running → failed。仍保留已执行题数，便于算分。 */
    public void markTrialFailed(Long trialId, Map<String, Object> summary,
                                int executedCaseCount, String errorMessage) {
        closeTrial(trialId, "failed", summary, executedCaseCount, errorMessage);
    }

    private void closeTrial(Long trialId, String status, Map<String, Object> summary,
                            int executedCaseCount, String errorMessage) {
        if (!TRIAL_TERMINAL.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "trial 终态只能是 " + TRIAL_TERMINAL);
        }
        assertRunNotTerminal(trialId);
        Map<String, Object> row = one("""
                SELECT status, planned_case_count FROM eval_trial WHERE id = ?
                """, trialId);
        int planned = ((Number) row.get("planned_case_count")).intValue();
        if (executedCaseCount < 0 || executedCaseCount > planned) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "executedCaseCount=" + executedCaseCount + " 越界（planned=" + planned + "）");
        }
        // duration_ms 在 SQL 里算，避免应用与库时钟不一致
        int n = jdbc.update("""
                UPDATE eval_trial SET
                  status = ?,
                  finished_at = now(),
                  duration_ms = CASE WHEN started_at IS NULL THEN NULL
                                     ELSE (EXTRACT(EPOCH FROM (now() - started_at)) * 1000)::int END,
                  executed_case_count = ?,
                  summary = ?::jsonb,
                  error_message = ?
                WHERE id = ? AND status = 'running'
                """, status, executedCaseCount, toJson(summary), truncate(errorMessage, 1000), trialId);
        if (n == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "trial " + trialId + " 当前不是 running（旧状态=" + row.get("status")
                            + "），eval_trial_guard 只允许 pending/running 时修改");
        }
    }

    /** run 已终态时不允许再推 trial（否则会写出"run 已完成但 trial 还在跑"的鬼数据）。 */
    private void assertRunNotTerminal(Long trialId) {
        List<String> st = jdbc.queryForList("""
                SELECT r.status FROM eval_run r JOIN eval_trial t ON t.run_id = r.id WHERE t.id = ?
                """, String.class, trialId);
        if (st.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "trial 不存在：" + trialId);
        }
        if (RUN_TERMINAL.contains(st.get(0))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "所属 run 已终态（" + st.get(0) + "），不能再推进 trial");
        }
    }

    // ============================== 逐题落库 / 读回 ==============================

    /**
     * 落一行逐题结果。<b>本方法不判分</b>：CaseJudge 由执行器调用，这里只负责把判定与快照持久化。
     *
     * <p>三条硬约束：
     * <ol>
     *   <li>{@code answer_sha256} 必须是 sha256(answer_full 的 UTF-8 字节)，否则
     *       V23 的 {@code ck_eval_case_answer_full_integrity} 直接拒；</li>
     *   <li>{@code error} 原样直传，禁止 truncate/trim/归一；error 非空时 {@code recall_any}
     *       必须显式 FALSE（{@code ck_eval_case_error_has_verdict}）；</li>
     *   <li>V21 的 bool/int 列保持{@link #resultDigest(Long)} 依赖的原语义，
     *       明细写入 V24 的 *_detail 列（同一判定的两种视图）。</li>
     * </ol>
     *
     * <p>单条 INSERT + {@code ON CONFLICT DO NOTHING}：重复执行不覆盖已有行，而是抛 409。
     * 静默覆盖会让"重跑"伪装成"首次跑"，审计链上的 result_digest 就对不上。
     *
     * @return 新插入行的 id
     */
    public long saveCaseResult(long trialId, ScoringInput input, CaseVerdict verdict,
                               String answerFull, String clientError) {
        if (input == null || verdict == null) {
            throw new IllegalArgumentException("saveCaseResult: input 与 verdict 均不能为空");
        }
        String full = answerFull == null ? "" : answerFull;
        Boolean recallAny = verdict.recallAny();
        // 判分器 error 分支已经显式写 false；这里再兜一次，防止将来判分器改了口径而 DB 约束炸在半路。
        if (clientError != null && recallAny == null) {
            recallAny = Boolean.FALSE;
        }

        List<Object> args = new ArrayList<>(45);
        args.add(trialId);                                                    // 1
        args.add(truncate(verdict.id(), 32));                                 // 2
        args.add(verdict.split() == null ? "dev" : truncate(verdict.split(), 16)); // 3
        args.add(truncate(verdict.cat(), 32));                                // 4
        args.add(truncate(verdict.expectAction(), 16));                       // 5
        args.add(truncate(verdict.mode(), 32));                               // 6
        args.add(truncate(verdict.retrievalMode(), 32));                      // 7
        args.add(truncate(verdict.gateReason(), 128));                        // 8
        args.add(jsonArrayOrEmpty(verdict.sources()));                        // 9
        args.add(jsonArrayOrEmpty(verdict.citations()));                      // 10
        args.add(jsonArrayOrEmpty(verdict.invalidCitations()));               // 11
        args.add(toJson(verdict.fieldHits()));                                // 12
        args.add(jsonArrayOrEmpty(verdict.missingGroups()));                  // 13
        args.add(toJson(verdict.timings()));                                  // 14
        args.add(jsonArrayOrEmpty(verdict.attempts()));                       // 15
        args.add(preview(full, 2000));                                        // 16
        args.add(full.codePointCount(0, full.length()));                      // 17
        args.add(sha256(full));                                               // 18
        args.add(full);                                                       // 19 answer_full 原文：不截断/trim/归一
        String question = input.caseSpec() == null || input.caseSpec().q() == null
                ? "" : input.caseSpec().q();                                  // 20
        args.add(question);
        args.add(clientError);                                                // 21 原样
        args.add(toIntMs(verdict.clientMs()));                                // 22
        args.add(recallAny);                                                  // 23
        args.add(verdict.recallAll());                                        // 24
        args.add(verdict.top1Hit());                                          // 25
        args.add(verdict.zeroSources());                                      // 26
        args.add(verdict.forbiddenHits() == null ? 0 : verdict.forbiddenHits().size()); // 27
        args.add(verdict.polluted() != null && !verdict.polluted().isEmpty()); // 28
        args.add(verdict.refused());                                          // 29
        args.add(verdict.verified());                                         // 30
        args.add(truncate(verdict.unverifiedReason(), 255));                  // 31
        args.add(truncate(verdict.failureReason(), 255));                     // 32
        args.add(sha256(canonicalJson(input)));                               // 33
        args.add(SCORE_VERSION);                                              // 34
        args.add(toJson(verdict));                                            // 35
        args.add(truncate(verdict.top1(), 64));                               // 36
        args.add(verdict.hitAt1());                                           // 37
        args.add(verdict.hitAt3());                                           // 38
        args.add(verdict.hitAt5());                                           // 39
        args.add(verdict.mrrAt5());                                           // 40
        args.add(verdict.ndcgAt5());                                          // 41
        args.add(truncate(verdict.observedFailureReason(), 255));             // 42
        args.add(jsonArrayOrEmpty(verdict.failureSecondary()));               // 43
        args.add(jsonArrayOrEmpty(verdict.polluted()));                       // 44
        args.add(jsonArrayOrEmpty(verdict.forbiddenHits()));                  // 45

        Long id;
        try {
            id = jdbc.queryForObject("""
                    INSERT INTO eval_case_result
                      (trial_id, case_id, split, cat, expect_action, mode, retrieval_mode, gate_reason,
                       sources, citations, invalid_citations, field_hits, missing_groups, timings, attempts,
                       answer_preview, answer_chars, answer_sha256, answer_full, question, error, client_ms,
                       recall_any, recall_all, top1_hit, zero_sources, forbidden_hits, polluted, refusal,
                       verified, unverified_reason, failure_reason,
                       answer_scoring_input_digest, score_version, verdict, top1,
                       hit_at_1, hit_at_3, hit_at_5, mrr_at_5, ndcg_at_5,
                       observed_failure_reason, failure_secondary, polluted_detail, forbidden_hits_detail)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?,
                            ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb,
                            ?, ?, ?, ?, ?, ?, ?,
                            ?, ?, ?, ?, ?, ?, ?,
                            ?, ?, ?,
                            ?, ?, ?::jsonb, ?,
                            ?, ?, ?, ?, ?,
                            ?, ?::jsonb, ?::jsonb, ?::jsonb)
                    ON CONFLICT (trial_id, case_id) DO NOTHING
                    RETURNING id
                    """, Long.class, args.toArray());
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "逐题结果重复：trial=" + trialId + ", case=" + verdict.id()
                            + "（V21 uk_eval_case 已拒绝覆盖，请新建 run 重跑）", e);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "逐题落库失败（约束不满足）：" + e.getMostSpecificCause().getMessage(), e);
        }
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "逐题结果重复：trial=" + trialId + ", case=" + verdict.id());
        }
        return id;
    }

    /**
     * 按 trial / case 顺序读回逐题结果（供报告与页面）。JSONB 列在 Java 侧已解析成 List/Map。
     * 键名统一 camelCase，与 REST 响应一致，避免前端在 snake_case 与 camelCase 之间猜。
     */
    public List<Map<String, Object>> caseResults(long runId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT t.id AS trial_id, t.experiment_label, t.llm_label, t.llm_provider_id, t.qa_enabled,
                       c.id AS case_row_id, c.case_id, c.split, c.cat, c.expect_action, c.mode,
                       c.retrieval_mode, c.gate_reason, c.question, c.answer_full, c.answer_preview,
                       c.answer_chars, c.answer_sha256, c.client_ms, c.error,
                       c.sources, c.citations, c.invalid_citations, c.field_hits, c.missing_groups,
                       c.timings, c.attempts,
                       c.recall_any, c.recall_all, c.top1_hit, c.zero_sources, c.forbidden_hits,
                       c.polluted, c.refusal, c.verified, c.unverified_reason, c.failure_reason,
                       c.answer_scoring_input_digest, c.score_version, c.verdict, c.top1,
                       c.hit_at_1, c.hit_at_3, c.hit_at_5, c.mrr_at_5, c.ndcg_at_5,
                       c.observed_failure_reason, c.failure_secondary, c.polluted_detail,
                       c.forbidden_hits_detail
                FROM eval_case_result c JOIN eval_trial t ON t.id = c.trial_id
                WHERE t.run_id = ?
                ORDER BY t.experiment_label, t.llm_label, t.qa_enabled, c.case_id
                """, runId);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", r.get("case_row_id"));
            v.put("trialId", r.get("trial_id"));
            v.put("experimentLabel", r.get("experiment_label"));
            v.put("llmLabel", r.get("llm_label"));
            v.put("llmProviderId", r.get("llm_provider_id"));
            v.put("qaEnabled", r.get("qa_enabled"));
            v.put("caseId", r.get("case_id"));
            // 注意 hitAt1 / mrrAt5 这类"数字夹在驼峰里"的键不能靠通用 snake_case 转换
            // （会得到 hit_at1 / mrr_at5），必须逐字映射。
            for (String k : List.of("split", "cat", "expectAction", "question", "answerFull",
                    "answerPreview", "recallAny", "recallAll", "top1Hit", "zeroSources", "polluted",
                    "refusal", "verified", "top1", "scoreVersion", "observedFailureReason")) {
                String col = k.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
                v.put(k, r.get(col));
            }
            v.put("hitAt1", r.get("hit_at_1"));
            v.put("hitAt3", r.get("hit_at_3"));
            v.put("hitAt5", r.get("hit_at_5"));
            v.put("mrrAt5", r.get("mrr_at_5"));
            v.put("ndcgAt5", r.get("ndcg_at_5"));
            v.put("mode", r.get("mode"));
            v.put("retrievalMode", r.get("retrieval_mode"));
            v.put("gateReason", r.get("gate_reason"));
            v.put("answerChars", r.get("answer_chars"));
            v.put("answerSha256", r.get("answer_sha256"));
            v.put("clientMs", r.get("client_ms"));
            v.put("error", r.get("error"));
            v.put("forbiddenHits", r.get("forbidden_hits"));
            v.put("unverifiedReason", r.get("unverified_reason"));
            v.put("failureReason", r.get("failure_reason"));
            v.put("answerScoringInputDigest", r.get("answer_scoring_input_digest"));
            for (String k : List.of("sources", "citations", "invalidCitations", "fieldHits",
                    "missingGroups", "timings", "attempts", "verdict", "failureSecondary",
                    "pollutedDetail", "forbiddenHitsDetail")) {
                String col = k.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
                v.put(k, jsonb(r.get(col)));
            }
            // 前端兼容别名
            v.put("query", v.get("question"));
            v.put("answer", v.get("answerFull"));
            // 按问法拆解需要 variant：优先从 verdict 取，顶层冗余一份，避免前端解析路径不稳
            v.put("variant", variantOf(v.get("verdict")));
            out.add(v);
        }
        return out;
    }

    // ============================== 收口 ==============================

    /**
     * run 收口：写终态 + 计数 + summary + result_digest，并在**同一事务**内落审计链。
     *
     * <p>UPDATE 只有一条，SET 里同时包含 {@code status}、计数、summary、result_digest。
     * 不能先写 summary 再改 status：{@code eval_run_guard} 判的是 OLD.status，
     * 第一次 UPDATE 把 status 写成终态后，第二次 UPDATE 的 OLD.status 已是终态，
     * 除 voided 三列外一律 RAISE —— 那是最容易踩的一脚。
     *
     * <p>计数不从调用方传，直接从 eval_trial 聚合：调用方多算一遍就会和
     * {@code ck_eval_run_counts} 打架（executed + skipped <= planned）。
     * {@code skipped = planned - executed}（含压根没开跑的 trial），
     * 并额外在 summary 里给 {@code trialsNotRun} 以便区分"跳过"与"没跑"。
     */
    @Transactional
    public Map<String, Object> finishRun(Long runId, String status, String errorMessage) {
        return finishRun(runId, status, errorMessage, null);
    }

    /**
     * 带判分聚合的收口。eval_run_guard 禁止终态后再 UPDATE，所以 summaryA 的产出必须在
     * 这**一条** UPDATE 里写进去，不能先 finishRun 再补写 summary。
     * scoreSummary 的 snake_case 键（recall_any / hit_at_1 / …）平铺进 summary 顶层，
     * 与 run_eval.py 的报告键名一致；status / 计数 / resultDigest 仍是本服务计算，不接受外部传入。
     */
    @Transactional
    public Map<String, Object> finishRun(Long runId, String status, String errorMessage,
                                         Map<String, Object> scoreSummary) {
        String st = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
        if (!RUN_TERMINAL.contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "run 终态只能是 completed / failed / cancelled，实际 " + status);
        }
        Map<String, Object> run = one("""
                SELECT id, status, voided, planned_trial_count, planned_case_count,
                       git_commit, git_dirty, image_digest, golden_version, golden_sha256,
                       data_snapshot_sha, config_hash, env_hash, source_hash, created_at
                FROM eval_run WHERE id = ?
                """, runId);
        if (Boolean.TRUE.equals(run.get("voided"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "run 已逻辑归档（voided），不能收口");
        }
        if (RUN_TERMINAL.contains(String.valueOf(run.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "run 已终态（" + run.get("status") + "），重复收口只会撞 eval_run_guard");
        }

        int plannedTrial = ((Number) run.get("planned_trial_count")).intValue();
        int plannedCase = ((Number) run.get("planned_case_count")).intValue();
        Map<String, Object> agg = one("""
                SELECT count(*) FILTER (WHERE status IN ('completed','failed')) AS done_trials,
                       count(*) FILTER (WHERE status IN ('pending','running'))  AS open_trials,
                       COALESCE(sum(executed_case_count), 0)                    AS executed
                FROM eval_trial WHERE run_id = ?
                """, runId);
        int doneTrials = ((Number) agg.get("done_trials")).intValue();
        int openTrials = ((Number) agg.get("open_trials")).intValue();
        int executed = ((Number) agg.get("executed")).intValue();
        int skipped = Math.max(0, plannedCase - executed);

        String resultDigest = resultDigest(runId);
        String summaryJson = toJson(summaryOf(run, st, plannedTrial, doneTrials, openTrials,
                plannedCase, executed, skipped, resultDigest, errorMessage, scoreSummary));

        // ⚠ 一条 UPDATE 写完，不要拆
        int n = jdbc.update("""
                UPDATE eval_run SET
                  status = ?,
                  finished_at = now(),
                  trial_count = ?,
                  executed_case_count = ?,
                  skipped_case_count = ?,
                  summary = ?::jsonb,
                  result_digest = ?,
                  error_message = ?
                WHERE id = ? AND status IN ('pending','running')
                """, st, doneTrials, executed, skipped, summaryJson, resultDigest,
                truncate(errorMessage, 2000), runId);
        if (n == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "run " + runId + " 收口失败：状态已被其它事务推进（并发收口）");
        }

        appendAudit(run, st, plannedTrial, doneTrials, openTrials, plannedCase,
                executed, skipped, resultDigest, errorMessage);

        log.info("eval_run 收口 runId={} status={} trials={}/{} cases={}/{} digest={}",
                runId, st, doneTrials, plannedTrial, executed, plannedCase, resultDigest);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", runId);
        out.put("status", st);
        out.put("trialCount", doneTrials);
        out.put("openTrialCount", openTrials);
        out.put("plannedCaseCount", plannedCase);
        out.put("executedCaseCount", executed);
        out.put("skippedCaseCount", skipped);
        out.put("resultDigest", resultDigest);
        return out;
    }

    /**
     * 审计载荷：<b>指纹全放</b>（复现靠它）、<b>结论只放聚合</b>、<b>明细只放摘要</b>。
     * 不放逐题正文/来源：审计链是长期留存且要跨环境比对的，逐题细节属于产物文件（artifact_ref）。
     */
    private void appendAudit(Map<String, Object> run, String status, int plannedTrial, int doneTrials,
                             int openTrials, int plannedCase, int executed, int skipped,
                             String resultDigest, String errorMessage) {
        EvalAuditHook hook = auditHook.getIfAvailable();
        if (hook == null) {
            // 审计不可缺省：宁可整笔回滚，也不要留下"跑完了但链上没有"的 run
            throw new IllegalStateException(
                    "未装配 EvalAuditHook（app 模块的 HashChainService 适配器缺失）；"
                            + "评测 run 必须在同一事务内落审计链，拒绝提交");
        }
        Long runId = ((Number) run.get("id")).longValue();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("status", status);
        payload.put("plannedTrialCount", plannedTrial);
        payload.put("trialCount", doneTrials);
        payload.put("openTrialCount", openTrials);
        payload.put("plannedCaseCount", plannedCase);
        payload.put("executedCaseCount", executed);
        payload.put("skippedCaseCount", skipped);
        payload.put("resultDigest", resultDigest);
        if (errorMessage != null && !errorMessage.isBlank()) {
            payload.put("errorMessage", truncate(errorMessage, 500));
        }
        // 五个复现指纹 + 三个配置指纹，一个都不省
        payload.put("gitCommit", run.get("git_commit"));
        payload.put("gitDirty", run.get("git_dirty"));
        payload.put("imageDigest", run.get("image_digest"));
        payload.put("goldenVersion", run.get("golden_version"));
        payload.put("goldenSha256", run.get("golden_sha256"));
        payload.put("dataSnapshotSha", run.get("data_snapshot_sha"));
        payload.put("configHash", run.get("config_hash"));
        payload.put("envHash", run.get("env_hash"));
        payload.put("sourceHash", run.get("source_hash"));
        hook.append("eval-run-" + runId + "-" + UUID.randomUUID(),
                "run." + status, "eval_run:" + runId, payload);
    }

    // ============================== 明细摘要 ==============================

    /**
     * 对 {@code eval_case_result} 的明细算稳定摘要（供审计 payload 与 run 对比）。
     *
     * <p>稳定性来自三点，少一条两次同样结果就会算出不同 digest：
     * <ol>
     *   <li>排序键是 {@code (experiment_label, llm_label, qa_enabled, case_id)}——
     *       只按 case_id 排不够，同一道题在多个 trial 里都有一行；</li>
     *   <li>NULL 用固定记号 {@code ␀}，不能用空串（否则 null 与 '' 撞成同一个摘要）；</li>
     *   <li>字段之间用不可见分隔符 {@code ␁}、行之间用 {@code ␂}，避免
     *       "a|b" 与 "a" + "|b" 之类的拼接歧义。</li>
     * </ol>
     */
    public String resultDigest(Long runId) {
        List<String> lines = jdbc.query("""
                SELECT c.case_id, t.experiment_label, t.llm_label, t.qa_enabled,
                       c.split, c.verified, c.recall_any, c.recall_all, c.top1_hit,
                       c.zero_sources, c.forbidden_hits, c.polluted, c.refusal,
                       c.answer_sha256, c.unverified_reason, c.failure_reason
                FROM eval_case_result c
                JOIN eval_trial t ON t.id = c.trial_id
                WHERE t.run_id = ?
                ORDER BY t.experiment_label, t.llm_label, t.qa_enabled, c.case_id
                """, (rs, i) -> String.join("\u2401",
                nz(rs.getString("case_id")),
                nz(rs.getString("experiment_label")),
                nz(rs.getString("llm_label")),
                nz(String.valueOf(rs.getObject("qa_enabled"))),
                nz(rs.getString("split")),
                nz(String.valueOf(rs.getObject("verified"))),
                nz(String.valueOf(rs.getObject("recall_any"))),
                nz(String.valueOf(rs.getObject("recall_all"))),
                nz(String.valueOf(rs.getObject("top1_hit"))),
                nz(String.valueOf(rs.getObject("zero_sources"))),
                nz(String.valueOf(rs.getObject("forbidden_hits"))),
                nz(String.valueOf(rs.getObject("polluted"))),
                nz(String.valueOf(rs.getObject("refusal"))),
                nz(rs.getString("answer_sha256")),
                nz(rs.getString("unverified_reason")),
                nz(rs.getString("failure_reason"))), runId);

        StringBuilder sb = new StringBuilder("rows=").append(lines.size());
        for (String line : lines) {
            sb.append('\u2402').append(line);
        }
        return sha256(sb.toString());
    }

    // ============================== config_snapshot / config_hash ==============================

    /**
     * config_snapshot：存"能复现这次 run 的全部输入"，不是存引用。
     * <p>含 envBaseline（overrides 为空时的 18 键全量），这样以后环境变量变了，
     * 也能看出当时的基线是什么——每个 trial 的 overrides 已经是被 env 补全后的值，
     * 但"哪些键本来就没写"这件事只有基线能还原。
     */
    private Map<String, Object> configSnapshot(EvalExperiment exp, EvalGoldenSet.Snapshot g,
                                               int caseCount, List<TrialSpec> specs) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("schemaVersion", SCHEMA_VERSION);

        Map<String, Object> ex = new LinkedHashMap<>();
        ex.put("id", exp.getId());
        ex.put("name", exp.getName());
        ex.put("experimentCodes", exp.getExperimentCodes());
        ex.put("llmProviderIds", exp.getLlmProviderIds());
        ex.put("includeNoLlm", exp.isIncludeNoLlm());
        ex.put("qaEnabled", exp.isQaEnabled());
        ex.put("repeat", exp.getRepeat());
        ex.put("warmup", exp.getWarmup());
        ex.put("splitFilter", exp.getSplitFilter());
        snap.put("experiment", ex);

        Map<String, Object> gs = new LinkedHashMap<>();
        gs.put("version", g.version());
        gs.put("sha256", g.sha256());
        gs.put("path", g.path());
        gs.put("bySplit", g.bySplit());
        gs.put("caseCount", caseCount);
        snap.put("golden", gs);

        snap.put("envBaseline", tiers.resolveEffective(Map.of()));
        snap.put("warmupPerTrial", exp.getWarmup());
        snap.put("plannedTrialCount", specs.size());
        snap.put("plannedCaseCount", Math.multiplyExact(specs.size(), caseCount));

        List<Map<String, Object>> trials = new ArrayList<>(specs.size());
        for (TrialSpec s : specs) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("experimentLabel", s.experimentLabel());
            t.put("llmLabel", s.llmLabel());
            t.put("llmProviderId", s.llmProviderId());
            t.put("qaEnabled", s.qaEnabled());
            t.put("caseCount", s.caseCount());
            t.put("trialConfigHash", s.trialConfigHash());

            // ---- 可审计性：让快照自己解释"哪些键在这条链上其实没生效" ----
            // 只写 overrides 是不够的：E1 的 overrides 里 structured/lexical/semantic 都是 true
            // （它只覆盖了 mode，其余 17 键落环境默认），审计的人看到三个 true 只能得出
            // "E1 跑的是三路全开"——而实际 legacy 分支根本不读这三个开关。
            // 报告在这一点上不能靠"读者自己去翻 Java 注释"才不说谎。
            // 判据必须走 params.hybrid()，与 HybridRecallService.enabled() 同一份实现；
            // 这里另写 "hybrid".equals(...) 就是又造一处会漂移的实现。
            boolean hybridPath = paramsOf(s.overrides()).hybrid();
            t.put("effectivePath", hybridPath ? "hybrid" : "legacy");
            t.put("inactiveOverrides", hybridPath ? List.of() : LEGACY_INACTIVE_KEYS);

            t.put("overrides", s.overrides());
            trials.add(t);
        }
        snap.put("trials", trials);
        return snap;
    }

    /**
     * config_hash：用于 {@code idx_eval_run_cmp (config_hash, golden_sha256)} 找"可比 run"。
     *
     * <p><b>规范化规则（两次同样配置必须算出同一个 hash）</b>：
     * <ol>
     *   <li>只取语义字段：{@code schemaVersion, splitFilter, repeat, warmup, caseCount,
     *       trials[{experimentLabel, llmLabel, llmProviderId, qaEnabled, trialConfigHash}]}；</li>
     *   <li><b>排除</b>会变但无语义的东西：experiment 的 id/name、operator、时间戳、
     *       golden path。尤其 <b>不把 golden_sha256 放进来</b>——它已经是独立列并且与
     *       config_hash 组成联合索引，放进来会让"同配置不同题库"和"不同配置同题库"
     *       混成一个维度；</li>
     *   <li>所有 Map 递归转 {@link TreeMap} 让键有序，序列化不产生空白，
     *       数字按 Jackson 默认形式（整数不带 .0）。否则同一份配置换个键插入顺序
     *       就会算出不同 hash，索引彻底失效。</li>
     * </ol>
     */
    private String configHash(EvalExperiment exp, int caseCount, List<TrialSpec> specs) {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("schemaVersion", SCHEMA_VERSION);
        in.put("splitFilter", exp.getSplitFilter());
        in.put("repeat", exp.getRepeat());
        in.put("warmup", exp.getWarmup());
        in.put("caseCount", caseCount);
        List<Map<String, Object>> trials = new ArrayList<>(specs.size());
        for (TrialSpec s : specs) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("experimentLabel", s.experimentLabel());
            t.put("llmLabel", s.llmLabel());
            t.put("llmProviderId", s.llmProviderId());
            t.put("qaEnabled", s.qaEnabled());
            t.put("trialConfigHash", s.trialConfigHash());
            trials.add(t);
        }
        in.put("trials", trials);
        return sha256(canonicalJson(in));
    }

    // ============================== 工具 ==============================

    /**
     * 把"18 键全量的 overrides"还原成 {@link SearchParams}，用于判定 {@code effectivePath}。
     * <p>基座取环境值只为满足 {@code of()} 的全量性；{@code overrides} 本身是 18 键全量，
     * 每个键都会被覆写，所以结果与"当前环境变量是什么"无关。
     */
    private SearchParams paramsOf(Map<String, Object> overrides18) {
        return SearchParams.of(searchProps).with(overrides18);
    }

    private Map<String, Object> summaryOf(Map<String, Object> run, String status, int plannedTrial,
                                          int doneTrials, int openTrials, int plannedCase,
                                          int executed, int skipped, String resultDigest,
                                          String errorMessage, Map<String, Object> scoreSummary) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("status", status);
        s.put("plannedTrialCount", plannedTrial);
        s.put("trialCount", doneTrials);
        s.put("trialsNotRun", Math.max(0, plannedTrial - doneTrials));
        s.put("openTrialCount", openTrials);
        s.put("plannedCaseCount", plannedCase);
        s.put("executedCaseCount", executed);
        s.put("skippedCaseCount", skipped);
        s.put("completedRatio", plannedCase == 0 ? null : (double) executed / plannedCase);
        s.put("resultDigest", resultDigest);
        s.put("configHash", run.get("config_hash"));
        s.put("goldenSha256", run.get("golden_sha256"));
        if (scoreSummary != null) {
            s.putAll(scoreSummary); // snake_case 判分键平铺；与本类 camelCase 键不冲突
        }
        if (errorMessage != null && !errorMessage.isBlank()) {
            s.put("errorMessage", truncate(errorMessage, 500));
        }
        return s;
    }

    private Integer caseCountOf(EvalGoldenSet.Snapshot g, EvalExperiment exp) {
        String split = exp.getSplitFilter() == null ? "dev" : exp.getSplitFilter().toLowerCase(Locale.ROOT);
        Integer cc = g.caseCount(split);
        if (cc == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "golden 集里没有 split=" + split + " 的题（实际有：" + g.bySplit().keySet()
                            + "），无法计算题数");
        }
        return cc;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "目标记录不存在");
        }
        return rows.get(0);
    }

    private static String nz(String s) {
        return s == null ? "\u2400" : s;
    }

    private String canonicalJson(Object o) {
        try {
            return json.writeValueAsString(canonical(o));
        } catch (Exception e) {
            throw new IllegalStateException("canonical json 序列化失败", e);
        }
    }

    /** 递归排序 Map 键；List 保持顺序（顺序本身是语义的一部分）。 */
    private Object canonical(Object o) {
        if (o instanceof Map<?, ?> m) {
            TreeMap<String, Object> t = new TreeMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                t.put(String.valueOf(e.getKey()), canonical(e.getValue()));
            }
            return t;
        }
        if (o instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object v : l) {
                out.add(canonical(v));
            }
            return out;
        }
        // 整数值的浮点归一：JSON 里 60 与 60.0 是同一个配置，不能算出两个 hash。
        // （resolveEffective 出来本来就是 Integer，这一层是防"以后有人把原始
        //   overrides 塞进 hash 输入"时埋雷；实测 60 与 60.0 会渲染成 "60"/"60.0"。）
        if (o instanceof Double d && Double.isFinite(d) && d == Math.rint(d)) {
            return d.longValue();
        }
        if (o instanceof Float f && Float.isFinite(f) && f == Math.rint(f)) {
            return f.longValue();
        }
        return o;
    }

    private String toJson(Object o) {
        try {
            return json.writeValueAsString(o == null ? Map.of() : o);
        } catch (Exception e) {
            throw new IllegalStateException("json 序列化失败", e);
        }
    }

    /** 数组型 JSONB 列：null 落 []，不能落 {}（后者会被报告当成 Map）。 */
    private String jsonArrayOrEmpty(Object o) {
        try {
            return json.writeValueAsString(o == null ? List.of() : o);
        } catch (Exception e) {
            throw new IllegalStateException("json 数组序列化失败", e);
        }
    }

    /**
     * PG 的 JSONB 列在 JDBC 里可能是 String、PGobject，也可能是已经解析过的对象。
     *
     * <p>不能把 PGobject 原样返回：Jackson 会把它序列化成
     * {@code {"type":"jsonb","value":"{...}"}} 这种壳对象，逐题结果的 sources/verdict
     * 与报告分组都会读错（by_experiment / by_llm / by_cell 全变 null）。
     * 与 EvalController.jsonb 一致，用反射取 value，避免 policy 模块直接依赖 pgjdbc。
     */
    private Object jsonb(Object v) {
        String s;
        if (v instanceof String str) {
            s = str;
        } else if (v != null && v.getClass().getName().contains("PGobject")) {
            try {
                Object raw = v.getClass().getMethod("getValue").invoke(v);
                s = raw instanceof String str ? str : null;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("jsonb 取 PGobject.value 失败", e);
            }
        } else {
            return v;
        }
        if (s == null) {
            return null;
        }
        try {
            return json.readValue(s, Object.class);
        } catch (Exception e) {
            throw new IllegalStateException("jsonb 反序列化失败", e);
        }
    }

    /** 从已解析的 verdict 取 variant；不是 Map 时为 null（旧数据没有该字段）。 */
    private static String variantOf(Object verdict) {
        if (verdict instanceof Map<?, ?> m) {
            Object v = m.get("variant");
            if (v != null) {
                return String.valueOf(v);
            }
        }
        return null;
    }

    /** 预览按 code point 截，与 answer_chars 的口径一致；判分只读 answer_full。 */
    private static String preview(String s, int maxCodePoints) {
        if (s.codePointCount(0, s.length()) <= maxCodePoints) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, maxCodePoints));
    }

    /** client_ms 在 V21 是 INT；Double 的毫秒四舍五入，NaN/Infinity 落 null。 */
    private static Integer toIntMs(Double v) {
        if (v == null || !Double.isFinite(v)) {
            return null;
        }
        return (int) Math.round(v);
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 计算失败", e);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String longArray(List<Long> v) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < v.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v.get(i));
        }
        return sb.append('}').toString();
    }
}
