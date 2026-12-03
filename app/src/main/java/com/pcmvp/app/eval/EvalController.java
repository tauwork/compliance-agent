package com.pcmvp.app.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.eval.EvalExperimentService;
import com.pcmvp.policy.eval.EvalGoldenSet;
import com.pcmvp.policy.eval.EvalRunService;
import com.pcmvp.policy.eval.EvalTierService;
import com.pcmvp.policy.eval.domain.EvalExperiment;
import com.pcmvp.policy.eval.domain.EvalTier;
import com.pcmvp.policy.eval.scoring.Aggregates;
import com.pcmvp.policy.eval.scoring.CaseVerdict;
import com.pcmvp.system.domain.SysRole;
import com.pcmvp.system.domain.SysUser;
import com.pcmvp.system.mapper.SysRoleMapper;
import com.pcmvp.system.mapper.SysUserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 评测控制台 HTTP 层（档位 + 实验配置 + 网格预览）。
 *
 * <p><b>为什么放在 app 模块</b>：权限校验要读 sys_user / sys_role，这两个
 * Mapper 在 app 模块（{@code com.pcmvp.system.mapper}），而 policy-module
 * 不依赖 app。这与 ModelConfigController 的取舍完全一致（它的注释也写了同一理由）。
 *
 * <p><b>权限沿用项目现状</b>（没有动作级权限点，{@code sys_role_menu} 只有菜单级）：
 * 与 {@code ModelConfigController.requireAdmin} 同一套做法——不引入
 * Spring Security 注解，用私有方法 + ResponseStatusException(FORBIDDEN)。
 * 差异只有一处，且是刻意的：
 * <ul>
 *   <li>ModelConfigController 里 {@code userId == null ? 1L : userId} 会把
 *       <b>没带身份头的请求当成管理员</b>。评测控制台的读接口一旦能读配置、
 *       写接口能改档位语义，这个兜底等于没有鉴权，所以这里 **不做默认身份兜底**，
 *       缺少 X-User-Id 直接 403。（前端 api/index.js 一直有带该头，不影响页面。）</li>
 *   <li>读接口只要「存在且启用的用户」即可（评分配置不含业务正文）；
 *       写接口要求 admin。{@code eval:view} / {@code eval:config} 权限点落地后，
 *       把这两个方法换成动作级校验即可，端点签名不用改。</li>
 * </ul>
 *
 * <p>执行端点（POST /runs 及 GET /runs/*）已接线：建单后立即返回 202，
 * 实际执行在 {@link EvalExecutionService} 的守护线程池里跑，状态与结果全落 eval_* 表。
 */
@RestController
@RequestMapping("/api/eval")
public class EvalController {

    private static final Logger log = LoggerFactory.getLogger(EvalController.class);

    private final EvalTierService tiers;
    private final EvalExperimentService experiments;
    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EvalGoldenSet goldens;
    private final EvalRunService runs;
    private final EvalExecutionService executor;

    /** 估算系数：经验值，未在本项目实测，可用环境变量覆盖。 */
    private final long noLlmMsPerRequest;
    private final long llmMsPerRequest;

    public EvalController(EvalTierService tiers, EvalExperimentService experiments,
                          SysUserMapper userMapper, SysRoleMapper roleMapper,
                          JdbcTemplate jdbc, ObjectMapper json, EvalGoldenSet goldens,
                          EvalRunService runs, EvalExecutionService executor,
                          @Value("${app.eval.no-llm-ms-per-request:300}") long noLlmMsPerRequest,
                          @Value("${app.eval.llm-ms-per-request:1800}") long llmMsPerRequest) {
        this.tiers = tiers;
        this.experiments = experiments;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.jdbc = jdbc;
        this.json = json;
        this.goldens = goldens;
        this.runs = runs;
        this.executor = executor;
        this.noLlmMsPerRequest = noLlmMsPerRequest;
        this.llmMsPerRequest = llmMsPerRequest;
    }

    // ============================== 档位 ==============================

    /** 档位列表。默认只返回未删除的；includeDisabled=true 时连停用的一起返回。 */
    @GetMapping("/tiers")
    public List<Map<String, Object>> listTiers(
            @RequestParam(value = "includeDisabled", required = false) Boolean includeDisabled,
            @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (EvalTier t : tiers.list(!Boolean.TRUE.equals(includeDisabled))) {
            out.add(tierView(t));
        }
        return out;
    }

    @GetMapping("/tiers/{id}")
    public Map<String, Object> getTier(@PathVariable Long id,
                                       @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        return tierView(tiers.get(id));
    }

    /**
     * 新建档位。请求体里的 {@code builtin} 一律忽略：内置档位只能来自迁移脚本，
     * 不允许接口造出"伪内置"（删不掉也不敢改，会变成死配置）。
     */
    @PostMapping("/tiers")
    public Map<String, Object> createTier(@RequestBody Map<String, Object> body,
                                          @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireConfig(userId);
        EvalTier t = tiers.create(
                str(body, "code"), str(body, "name"), str(body, "description"),
                asMap(body.get("overrides")),
                asBool(body.get("enabled")), asInt(body.get("sortOrder")), userId);
        return tierView(t);
    }

    /**
     * 更新档位。字段不带 = 不修改；{@code overrides: {}} = 清空。
     * 内置档位改 overrides 会由 Service 抛 409，消息里直接告诉用户"去新建档位"。
     */
    @PutMapping("/tiers/{id}")
    public Map<String, Object> updateTier(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                          @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireConfig(userId);
        Map<String, Object> overrides = body.containsKey("overrides") && body.get("overrides") != null
                ? asMap(body.get("overrides")) : null;
        EvalTier t = tiers.update(id,
                str(body, "name"), str(body, "description"), overrides,
                asBool(body.get("enabled")), asInt(body.get("sortOrder")));
        return tierView(t);
    }

    @DeleteMapping("/tiers/{id}")
    public Map<String, Object> deleteTier(@PathVariable Long id,
                                          @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireConfig(userId);
        tiers.softDelete(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", true);
        out.put("id", id);
        return out;
    }

    /**
     * 这一档"实际是什么参数"：18 个键全量（缺省键已用环境值补齐）。
     * <p>页面预览必须用它，不能拿 {@code overrides} 直接显示——overrides 只是差额，
     * 用户看到 3 个键会以为其他 15 个是"关掉的"。
     */
    @GetMapping("/tiers/{id}/effective")
    public Map<String, Object> effective(@PathVariable Long id,
                                         @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        EvalTier t = tiers.get(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tier", tierView(t));
        out.put("effective", tiers.resolveEffective(t.getOverrides()));
        out.put("warnings", tiers.warnOverrides(t.getOverrides()));
        return out;
    }

    // ============================== 实验配置 ==============================

    @GetMapping("/experiments")
    public List<Map<String, Object>> listExperiments(
            @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (EvalExperiment e : experiments.list()) {
            out.add(experimentView(e));
        }
        return out;
    }

    @GetMapping("/experiments/{id}")
    public Map<String, Object> getExperiment(@PathVariable Long id,
                                             @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        return experimentView(experiments.get(id));
    }

    @PostMapping("/experiments")
    public Map<String, Object> createExperiment(@RequestBody Map<String, Object> body,
                                                @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireConfig(userId);
        EvalExperiment e = experiments.create(
                str(body, "name"),
                asStringList(body.get("experimentCodes")),
                asLongList(body.get("llmProviderIds")),
                asBool(body.get("includeNoLlm")), asBool(body.get("qaEnabled")),
                asInt(body.get("repeat")), asInt(body.get("warmup")),
                str(body, "splitFilter"), asBool(body.get("isDefault")), userId);
        return experimentView(e);
    }

    @PutMapping("/experiments/{id}")
    public Map<String, Object> updateExperiment(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                                @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireConfig(userId);
        EvalExperiment e = experiments.update(id,
                str(body, "name"),
                body.containsKey("experimentCodes") ? asStringList(body.get("experimentCodes")) : null,
                body.containsKey("llmProviderIds") ? asLongList(body.get("llmProviderIds")) : null,
                asBool(body.get("includeNoLlm")), asBool(body.get("qaEnabled")),
                asInt(body.get("repeat")), asInt(body.get("warmup")),
                str(body, "splitFilter"), asBool(body.get("isDefault")));
        return experimentView(e);
    }

    @DeleteMapping("/experiments/{id}")
    public Map<String, Object> deleteExperiment(@PathVariable Long id,
                                                @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireConfig(userId);
        experiments.softDelete(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deleted", true);
        out.put("id", id);
        return out;
    }

    // ============================== 网格预览 ==============================

    /**
     * 网格预览：选这些会跑多少个组合、多少请求、大概多久。
     *
     * <p>刻意不用一个"预计 20 分钟"的数字：给区间 + {@code basis}，让页面显示
     * "约 18–22 分钟"并说明系数来源。系数是经验值，没有实测依据（见 basis 文案）。
     *
     * <p>trial 轴展开只有一份实现：{@link EvalRunService#expandAxes(Long)}。本方法从
     * {@code TrialSpec} 聚合出 {@code tiers[]} / {@code llms[]} / {@code trialCount}，
     * 不再自己算笛卡尔积——否则"页面显示 12 个 trial、实际跑 10 个"无法被发现。
     */
    @GetMapping("/experiments/{id}/grid")
    public Map<String, Object> grid(@PathVariable Long id,
                                    @RequestParam(value = "strict", required = false) Boolean strict,
                                    @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        EvalExperiment exp = experiments.get(id);
        List<String> warnings = new ArrayList<>();

        // 唯一的展开来源。预览降级：展开为空（档位全停用 / LLM 轴为空）不抛 500，
        // 而是给出 warning + trialCount=0——与改造前的行为保持一致。
        List<EvalRunService.TrialSpec> specs;
        try {
            specs = runs.expandAxes(id);
        } catch (ResponseStatusException e) {
            specs = List.of();
            warnings.add("网格展开失败：" + e.getReason());
        }

        List<Map<String, Object>> tierViews = new ArrayList<>();
        Set<String> seenTier = new LinkedHashSet<>();
        for (EvalRunService.TrialSpec s : specs) {
            if (!seenTier.add(s.experimentLabel())) {
                continue;
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("code", s.experimentLabel());
            v.put("name", s.tierName());
            v.put("sortOrder", s.tierSortOrder());
            v.put("gateMode", s.overrides().get("gateMode"));
            tierViews.add(v);
            if ("on".equals(String.valueOf(s.overrides().get("gateMode")).toLowerCase(Locale.ROOT))) {
                warnings.add("档位 " + s.experimentLabel() + " 的 gateMode=on：门禁命中时不会进入 LLM 调用，"
                        + "实际耗时可能低于估算上限；但门禁本身是实验变量，不要用耗时反推命中率。");
            }
        }

        List<Map<String, Object>> llmViews = new ArrayList<>();
        Set<String> seenLlm = new LinkedHashSet<>();
        for (EvalRunService.TrialSpec s : specs) {
            if (!seenLlm.add(s.llmLabel())) {
                continue;
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("providerId", s.llmProviderId());
            v.put("label", s.llmDisplayLabel());
            llmViews.add(v);
        }
        // 停用模型的 warning 是"配置体检"，不是轴展开：单独查一次 enabled，不参与笛卡尔积。
        Set<Long> providerIds = new LinkedHashSet<>();
        for (EvalRunService.TrialSpec s : specs) {
            if (s.llmProviderId() != null) {
                providerIds.add(s.llmProviderId());
            }
        }
        if (!providerIds.isEmpty()) {
            for (Map<String, Object> p : jdbc.queryForList("""
                    SELECT id, name, enabled FROM sys_model_provider WHERE id = ANY (?::bigint[])
                    """, longArrayLiteral(providerIds))) {
                if (!Boolean.TRUE.equals(p.get("enabled"))) {
                    warnings.add("模型配置 " + p.get("id") + "（" + p.get("name") + "）已停用，"
                            + "对应 trial 会失败；如有意停用请从实验里移除。");
                }
            }
        }
        long llmCount = specs.stream().filter(s -> s.llmProviderId() != null).count();
        boolean qa = exp.isQaEnabled();
        List<Boolean> qaOptions = List.of(qa);

        long trialCount = specs.size();

        // 题数：从 golden 集读，不硬编码
        EvalGoldenSet.Snapshot golden = goldens.load();
        Integer caseCount = null;
        String split = exp.getSplitFilter() == null ? "dev" : exp.getSplitFilter().toLowerCase(Locale.ROOT);
        if (!golden.ok()) {
            // 绝不在这里兜 60 —— 兜了以后"题数 60"和"读不到 golden"长得一模一样，
            // 而 plannedRequests / 耗时估算会跟着一起错，最后是拿一个假数字去排期。
            if (Boolean.TRUE.equals(strict)) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, golden.error());
            }
            warnings.add(0, "【无法读取 golden 集，caseCount 与耗时估算未计算】" + golden.error());
        } else if ("all".equals(split)) {
            caseCount = golden.total();
        } else {
            caseCount = golden.bySplit().get(split);
            if (caseCount == null) {
                warnings.add("golden 集里没有 split=" + split + " 的题（实际有：" + golden.bySplit().keySet()
                        + "），题数与请求数无法计算。");
            }
        }

        Long plannedRequests = null;
        Map<String, Object> estimatedMinutes = null;
        if (caseCount != null) {
            int repeat = exp.getRepeat();
            int warmup = exp.getWarmup();
            // warmup 是 trial 级：每个 trial 参数不同、走不同代码分支，run 级 warmup 只热到第一个 trial
            long noLlmTrials = specs.stream().filter(s -> s.llmProviderId() == null).count();
            long llmTrials = llmCount;
            long requestsNoLlm = noLlmTrials * caseCount * repeat;
            long requestsLlm = llmTrials * caseCount;
            long warmupNoLlm = noLlmTrials * warmup;
            long warmupLlm = llmTrials * warmup;
            long warmupRequests = warmupNoLlm + warmupLlm;
            plannedRequests = requestsNoLlm + requestsLlm + warmupRequests;

            double totalMs = (requestsNoLlm + warmupNoLlm) * (double) noLlmMsPerRequest
                    + (requestsLlm + warmupLlm) * (double) llmMsPerRequest;
            long min = Math.round(totalMs * 0.8d / 60_000d);
            long max = Math.round(totalMs * 1.2d / 60_000d);
            if (totalMs > 0 && min == 0) {
                min = 1;
            }
            estimatedMinutes = new LinkedHashMap<>();
            estimatedMinutes.put("min", min);
            estimatedMinutes.put("max", Math.max(min, max));
            estimatedMinutes.put("basis", "无 LLM 档按 " + noLlmMsPerRequest + "ms/请求 × "
                    + requestsNoLlm + " 次；LLM 档按 " + llmMsPerRequest + "ms/请求 × " + requestsLlm
                    + " 次；含 trial 级 warmup " + warmupRequests + " 次（每 trial " + warmup
                    + " 次，无 LLM 档 " + warmupNoLlm + " + LLM 档 " + warmupLlm + "）；"
                    + "区间取 ±20%。两个系数是经验值，本项目未实测，"
                    + "可用 app.eval.no-llm-ms-per-request / app.eval.llm-ms-per-request 覆盖。");

            if (plannedRequests > 5000) {
                warnings.add("总请求数 " + plannedRequests + " 已超过 5000："
                        + "建议先按 dev split、单档位、单 LLM 做冒烟，再放开全网格。");
            }
        }
        if (trialCount == 0) {
            warnings.add("网格展开为 0 个 trial：请检查档位是否全部停用、LLM 维度是否为空。");
        }
        if (llmCount > 0) {
            warnings.add("LLM 维度强制 repeat=1（当前 repeat=" + exp.getRepeat()
                    + " 只对无 LLM 档生效），LLM 档的采样方差无法靠重复消除。");
        }
        if (exp.getWarmup() > 0 && trialCount > 0) {
            warnings.add("warmup 按 trial 级执行：共 " + (trialCount * exp.getWarmup())
                    + " 次（" + trialCount + " trial × " + exp.getWarmup() + "）。"
                    + "warmup 与正式答题都会走 /api/chat 写 agent_conversation / agent_message"
                    + "（评测账号 " + EvalRunService.EVAL_USER_ID + " 数据隔离，属预期），"
                    + "因此 eval_run.wrote_conversation 恒为 true——所谓「只读」指不改政策库/"
                    + "规则库等业务主数据，不是不写任何表。");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tiers", tierViews);
        out.put("llms", llmViews);
        out.put("qaOptions", qaOptions);
        out.put("trialCount", trialCount);
        out.put("caseCount", caseCount);
        out.put("plannedRequests", plannedRequests);
        out.put("estimatedMinutes", estimatedMinutes);
        out.put("warnings", warnings);
        // 附加：题数是"从哪个文件、哪一版"读出来的。不给这个，caseCount=60 就是
        // 一个无法追责的数字——golden 被改过也没人知道预览基于哪一版。
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("path", golden.path());
        g.put("version", golden.version());
        g.put("sha256", golden.sha256());
        g.put("bySplit", golden.bySplit());
        g.put("error", golden.error());
        out.put("golden", g);
        out.put("degraded", !golden.ok() || caseCount == null);
        return out;
    }

    // ============================== run 执行 / 报告 ==============================

    /**
     * 建单并异步执行。202 不是"跑完了"，是"已受理"——页面据此跳到 run 详情页轮询状态。
     * 身份头缺失直接 403，不做默认管理员兜底。
     */
    @PostMapping("/runs")
    public ResponseEntity<Map<String, Object>> createRun(@RequestBody Map<String, Object> body,
                                                         @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireAdmin(userId);
        Long experimentId = asLong(body.get("experimentId"));
        if (experimentId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "experimentId 必填");
        }
        EvalRunService.RunFingerprints fp = new EvalRunService.RunFingerprints(
                str(body, "gitCommit"), asBool(body.get("gitDirty")), str(body, "imageDigest"),
                str(body, "dataSnapshotSha"), str(body, "envHash"), str(body, "sourceHash"));
        EvalRunService.CreatedRun created = runs.createRun(experimentId, userId, fp);
        executor.executeAsync(created.runId());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", created.runId());
        out.put("status", "pending");
        out.put("experimentId", experimentId);
        out.put("trialCount", created.plannedTrialCount());
        out.put("plannedTrialCount", created.plannedTrialCount());
        out.put("plannedCaseCount", created.plannedCaseCount());
        out.put("configHash", created.configHash());
        out.put("goldenSha256", created.goldenSha256());
        out.put("goldenVersion", created.goldenVersion());
        log.info("eval run 受理 runId={} experimentId={} trials={} operator={}",
                created.runId(), experimentId, created.plannedTrialCount(), userId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(out);
    }

    /** run 列表（ newest first，不拉取 golden_snapshot 原文）。 */
    @GetMapping("/runs")
    public List<Map<String, Object>> listRuns(
            @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, experiment_id, operator_id, eval_user_id, wrote_conversation, status,
                       git_commit, git_dirty, image_digest, golden_version, golden_sha256,
                       data_snapshot_sha, config_hash, env_hash, source_hash,
                       planned_trial_count, trial_count, planned_case_count, executed_case_count,
                       skipped_case_count, summary, result_digest, error_message,
                       voided, void_reason, voided_by,
                       CASE WHEN finished_at IS NOT NULL
                            THEN (EXTRACT(EPOCH FROM (finished_at - created_at)) * 1000)::bigint
                       END AS wall_ms,
                       created_at, finished_at
                FROM eval_run ORDER BY id DESC LIMIT 200
                """);
        return rows.stream().map(this::runView).toList();
    }

    /** run 详情 + trial 列表。 */
    @GetMapping("/runs/{id}")
    public Map<String, Object> getRun(@PathVariable Long id,
                                      @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        Map<String, Object> row = runRow(id);
        Map<String, Object> out = runView(row);
        List<Map<String, Object>> trials = jdbc.queryForList("""
                SELECT id, experiment_label, llm_label, llm_provider_id, qa_enabled, status,
                       trial_config_hash, planned_case_count, executed_case_count, summary,
                       started_at, finished_at, duration_ms, error_message
                FROM eval_trial WHERE run_id = ? ORDER BY id
                """, id);
        List<Map<String, Object>> views = new ArrayList<>(trials.size());
        for (Map<String, Object> t : trials) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", t.get("id"));
            v.put("experimentLabel", t.get("experiment_label"));
            v.put("llmLabel", t.get("llm_label"));
            v.put("llmProviderId", t.get("llm_provider_id"));
            v.put("qaEnabled", t.get("qa_enabled"));
            v.put("status", t.get("status"));
            v.put("trialConfigHash", t.get("trial_config_hash"));
            v.put("plannedCaseCount", t.get("planned_case_count"));
            v.put("executedCaseCount", t.get("executed_case_count"));
            v.put("summary", jsonb(t.get("summary")));
            v.put("startedAt", t.get("started_at"));
            v.put("finishedAt", t.get("finished_at"));
            v.put("durationMs", t.get("duration_ms"));
            v.put("errorMessage", t.get("error_message"));
            views.add(v);
        }
        out.put("trials", views);
        return out;
    }

    /** 逐题结果（含 V23/V24 全部审计列）。 */
    @GetMapping("/runs/{id}/cases")
    public List<Map<String, Object>> cases(@PathVariable Long id,
                                           @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        runRow(id); // 404 优先于空数组，避免"run 不存在"和"run 没结果"长得一样
        return runs.caseResults(id);
    }

    /**
     * 可审计报告：summary 是 eval_run.summary 原值（已含 summaryA 的 28 键），
     * zero_coverage_metrics 与 summary 内同名键一致（null ≠ 0，前端显示为"无题可测"）。
     * provenance 把四个指纹全部带出来，使产物脱离代码库也能读对。
     */
    @GetMapping("/runs/{id}/report")
    public Map<String, Object> report(@PathVariable Long id,
                                      @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireViewer(userId);
        Map<String, Object> row = runRow(id);
        Map<String, Object> summary = jsonb(row.get("summary")) instanceof Map<?, ?> m
                ? castMap(m) : new LinkedHashMap<>();
        List<Map<String, Object>> cases = runs.caseResults(id);

        // 分组：从落库的 verdict 快照重算，不重新跑判分、也不读 golden 文件。
        Map<String, Object> grouped = groupReport(cases, json);
        String scoreVersion = (String) grouped.get("scoreVersion");

        Map<String, Object> provenance = new LinkedHashMap<>();
        provenance.put("golden_sha256", row.get("golden_sha256"));
        provenance.put("golden_version", row.get("golden_version"));
        provenance.put("config_hash", row.get("config_hash"));
        provenance.put("result_digest", row.get("result_digest"));
        provenance.put("score_version", scoreVersion == null ? EvalRunService.SCORE_VERSION : scoreVersion);
        provenance.put("git_commit", row.get("git_commit"));
        provenance.put("git_dirty", row.get("git_dirty"));
        provenance.put("image_digest", row.get("image_digest"));
        provenance.put("data_snapshot_sha", row.get("data_snapshot_sha"));
        provenance.put("env_hash", row.get("env_hash"));
        provenance.put("source_hash", row.get("source_hash"));
        provenance.put("status", row.get("status"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("zero_coverage_metrics", summary.get("zero_coverage_metrics"));
        out.put("cases", cases);
        out.put("by_experiment", grouped.get("by_experiment"));
        out.put("byTier", grouped.get("by_experiment")); // 前端兼容别名，保持原样
        out.put("by_llm", grouped.get("by_llm"));
        out.put("by_cell", grouped.get("by_cell"));
        out.put("llm_answer_summary", grouped.get("llm_answer_summary"));
        out.put("provenance", provenance);

        // ---- 性能与可读性改造：只做加法，旧字段保持不变 ----
        Object configSnapshot = jsonb(row.get("config_snapshot"));
        Map<String, Object> runMeta = runMeta(row, configSnapshot);
        fillExperimentMeta(runMeta, row.get("experiment_id"));
        out.put("run_meta", runMeta);
        out.put("trials", reportTrials(id));
        out.put("data_snapshot", dataSnapshot());
        out.put("config_snapshot", configSnapshot);
        return out;
    }

    /**
     * 报告顶部 run 摘要。所有字段允许为 null（null ≠ 0）：
     * 实验被删除时 name 退回 {@code experiment#id}，repeat/warmup 为 null。
     *
     * <p>{@code plannedRequests} 优先从 {@code config_snapshot.trials} 精确重算——LLM 档
     * 强制 repeat=1，不能笼统乘 repeat；快照缺失时退回
     * {@code trialCount × caseCount × repeat + trialCount × warmup}（与建单口径一致）。
     */
    static Map<String, Object> runMeta(Map<String, Object> row, Object configSnapshot) {
        Map<String, Object> meta = new LinkedHashMap<>();
        Object expId = row.get("experiment_id");
        meta.put("runId", row.get("id"));
        meta.put("experimentId", expId);
        meta.put("status", row.get("status"));
        meta.put("voided", row.get("voided"));
        meta.put("voidReason", row.get("void_reason"));
        meta.put("createdAt", row.get("created_at"));
        meta.put("finishedAt", row.get("finished_at"));
        meta.put("wallMs", row.get("wall_ms"));
        meta.put("plannedTrialCount", row.get("planned_trial_count"));
        meta.put("trialCount", row.get("trial_count"));
        meta.put("plannedCaseCount", row.get("planned_case_count"));
        meta.put("executedCaseCount", row.get("executed_case_count"));
        meta.put("skippedCaseCount", row.get("skipped_case_count"));
        meta.put("goldenVersion", row.get("golden_version"));
        // experimentName / repeat / warmup 由 report() 从实验表补齐（实验已删除则保持 null）
        meta.put("experimentName", null);
        meta.put("repeat", null);
        meta.put("warmup", null);
        meta.put("plannedRequests", plannedRequestsOf(configSnapshot,
                intOrNull(row.get("planned_trial_count")), intOrNull(row.get("planned_case_count")),
                null, null));
        return meta;
    }

    /**
     * 计划请求数（建单时的同一口径）：
     * 每个 trial 的 caseCount × (LLM 档 ? 1 : repeat) + trial 级 warmup。
     * 快照里没有 trials[] 时退回简化公式 trialCount × caseCount × repeat + trialCount × warmup。
     */
    @SuppressWarnings("unchecked")
    static Long plannedRequestsOf(Object configSnapshot, Integer trialCount, Integer caseCount,
                                  Integer repeatOverride, Integer warmupOverride) {
        Integer repeat = repeatOverride;
        Integer warmup = warmupOverride;
        List<Map<String, Object>> trials = null;
        if (configSnapshot instanceof Map<?, ?> snap) {
            Object expObj = snap.get("experiment");
            if (expObj instanceof Map<?, ?> exp) {
                if (repeat == null) repeat = intOrNull(exp.get("repeat"));
                if (warmup == null) warmup = intOrNull(exp.get("warmup"));
            }
            if (warmup == null) warmup = intOrNull(snap.get("warmupPerTrial"));
            Object trialsObj = snap.get("trials");
            if (trialsObj instanceof List<?> list) {
                trials = new ArrayList<>(list.size());
                for (Object o : list) {
                    if (o instanceof Map<?, ?> m) {
                        trials.add((Map<String, Object>) m);
                    }
                }
            }
        }
        if (trials != null && !trials.isEmpty()) {
            int total = 0;
            for (Map<String, Object> t : trials) {
                Integer c = intOrNull(t.get("caseCount"));
                if (c == null) {
                    return null;
                }
                boolean llm = t.get("llmProviderId") != null;
                int rep = llm ? 1 : (repeat == null ? 1 : repeat);
                total += c * rep;
            }
            int w = warmup == null ? 0 : warmup;
            return (long) total + (long) trials.size() * w;
        }
        if (trialCount == null || caseCount == null) {
            return null;
        }
        int rep = repeat == null ? 1 : repeat;
        int w = warmup == null ? 0 : warmup;
        return (long) trialCount * caseCount * rep + (long) trialCount * w;
    }

    private static Integer intOrNull(Object v) {
        if (v instanceof Number num) {
            return num.intValue();
        }
        if (v == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 从实验表补齐 name/repeat/warmup；实验已删除时只把 name 退回 experiment#id。 */
    private void fillExperimentMeta(Map<String, Object> meta, Object experimentId) {
        if (experimentId != null) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT name, repeat, warmup FROM eval_experiment WHERE id = ?", experimentId);
            if (!rows.isEmpty()) {
                Map<String, Object> e = rows.get(0);
                meta.put("experimentName", e.get("name"));
                meta.put("repeat", e.get("repeat"));
                meta.put("warmup", e.get("warmup"));
                return;
            }
        }
        meta.put("experimentName", experimentId == null ? null : "experiment#" + experimentId);
    }

    /** 报告用 trial 列表：只返回展示需要的列，不带 summary 大对象。 */
    private List<Map<String, Object>> reportTrials(long runId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, experiment_label, llm_label, status,
                       planned_case_count, executed_case_count, duration_ms
                FROM eval_trial WHERE run_id = ? ORDER BY id
                """, runId);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> t : rows) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", t.get("id"));
            v.put("experimentLabel", t.get("experiment_label"));
            v.put("llmLabel", t.get("llm_label"));
            v.put("status", t.get("status"));
            v.put("plannedCaseCount", t.get("planned_case_count"));
            v.put("executedCaseCount", t.get("executed_case_count"));
            v.put("durationMs", t.get("duration_ms"));
            out.add(v);
        }
        return out;
    }

    /**
     * 数据快照计数（现查现算，p0 数据量很小）。口径与 scripts/audit_p0_eval_quality.py 一致。
     * 表缺失/查询失败时整体返回 null，不影响报告其它字段（只做加法）。
     */
    private Map<String, Object> dataSnapshot() {
        try {
            Map<String, Object> r = jdbc.queryForMap("""
                    SELECT (SELECT count(*) FROM policy)                                    AS policies,
                           (SELECT count(*) FROM policy WHERE status <> 'archived')         AS active_policies,
                           (SELECT count(*) FROM clause)                                    AS clauses,
                           (SELECT count(*) FROM policy_chunk)                              AS chunks,
                           (SELECT count(*) FROM policy_chunk WHERE enabled)                AS enabled_chunks,
                           (SELECT count(*) FROM policy_chunk_embedding)                    AS embeddings,
                           (SELECT count(*) FROM policy_qa)                                 AS qa
                    """);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("policies", r.get("policies"));
            out.put("activePolicies", r.get("active_policies"));
            out.put("clauses", r.get("clauses"));
            out.put("chunks", r.get("chunks"));
            out.put("enabledChunks", r.get("enabled_chunks"));
            out.put("embeddings", r.get("embeddings"));
            out.put("qa", r.get("qa"));
            return out;
        } catch (RuntimeException e) {
            log.warn("data_snapshot 查询失败，报告该字段降级为 null：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 报告分组的纯计算部分（无 JDBC / 无 Spring 上下文），便于独立单测。
     * verdict==null 的行一律跳过——没有判分产出就不该出现在任何分母里。
     */
    static Map<String, Object> groupReport(List<Map<String, Object>> cases, ObjectMapper json) {
        Map<String, List<CaseVerdict>> byExperiment = new LinkedHashMap<>();
        Map<String, List<CaseVerdict>> byLlm = new LinkedHashMap<>();
        Map<String, List<CaseVerdict>> byCell = new LinkedHashMap<>();
        List<CaseVerdict> llmRows = new ArrayList<>();
        String scoreVersion = null;

        for (Map<String, Object> c : cases) {
            Object v = c.get("verdict");
            if (v == null) {
                continue;
            }
            CaseVerdict verdict = json.convertValue(v, CaseVerdict.class);
            String expLabel = c.get("experimentLabel") == null ? "unknown" : String.valueOf(c.get("experimentLabel"));
            String llmLabel = c.get("llmLabel") == null ? "none" : String.valueOf(c.get("llmLabel"));
            byExperiment.computeIfAbsent(expLabel, k -> new ArrayList<>()).add(verdict);
            byLlm.computeIfAbsent(llmLabel, k -> new ArrayList<>()).add(verdict);
            byCell.computeIfAbsent(expLabel + " / " + llmLabel, k -> new ArrayList<>()).add(verdict);
            if (!"none".equals(llmLabel)) {
                llmRows.add(verdict);
            }
            if (scoreVersion == null && c.get("scoreVersion") != null) {
                scoreVersion = String.valueOf(c.get("scoreVersion"));
            }
        }

        Map<String, Object> byExperimentOut = new LinkedHashMap<>();
        byExperiment.forEach((k, v) -> byExperimentOut.put(k, Aggregates.summaryA(v)));
        Map<String, Object> byLlmOut = new LinkedHashMap<>();
        byLlm.forEach((k, v) -> byLlmOut.put(k, Aggregates.summaryA(v)));
        Map<String, Object> byCellOut = new LinkedHashMap<>();
        byCell.forEach((k, v) -> byCellOut.put(k, Aggregates.summaryA(v)));

        Map<String, Object> llmAnswer;
        if (llmRows.isEmpty()) {
            llmAnswer = new LinkedHashMap<>();
            llmAnswer.put("n_cases", 0);
            llmAnswer.put("applicable", false);
            llmAnswer.put("reason", "本次 run 没有 LLM 档");
        } else {
            Map<String, Object> full = Aggregates.summaryA(llmRows);
            llmAnswer = new LinkedHashMap<>();
            for (String k : List.of("n_cases", "answer", "recall_any", "recall_all", "mrr_at_5", "ndcg_at_5")) {
                llmAnswer.put(k, full.get(k));
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("by_experiment", byExperimentOut);
        out.put("by_llm", byLlmOut);
        out.put("by_cell", byCellOut);
        out.put("llm_answer_summary", llmAnswer);
        out.put("scoreVersion", scoreVersion);
        return out;
    }

    /** 取消（best-effort）：返回 false 表示 run 已不在执行队列中。 */
    @PostMapping("/runs/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable Long id,
                                      @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireAdmin(userId);
        runRow(id);
        boolean accepted = executor.cancel(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", id);
        out.put("cancelAccepted", accepted);
        return out;
    }

    // ============================== 视图 ==============================

    private Map<String, Object> runRow(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, experiment_id, operator_id, eval_user_id, wrote_conversation, status,
                       git_commit, git_dirty, image_digest, golden_version, golden_sha256,
                       data_snapshot_sha, config_hash, env_hash, source_hash,
                       planned_trial_count, trial_count, planned_case_count, executed_case_count,
                       skipped_case_count, summary, result_digest, error_message,
                       config_snapshot, voided, void_reason, voided_by,
                       CASE WHEN finished_at IS NOT NULL
                            THEN (EXTRACT(EPOCH FROM (finished_at - created_at)) * 1000)::bigint
                       END AS wall_ms,
                       created_at, finished_at
                FROM eval_run WHERE id = ?
                """, id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "eval run 不存在：" + id);
        }
        return rows.get(0);
    }

    private Map<String, Object> runView(Map<String, Object> r) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", r.get("id"));
        v.put("runId", r.get("id"));
        v.put("experimentId", r.get("experiment_id"));
        v.put("operatorId", r.get("operator_id"));
        v.put("evalUserId", r.get("eval_user_id"));
        v.put("wroteConversation", r.get("wrote_conversation"));
        v.put("status", r.get("status"));
        v.put("plannedTrialCount", r.get("planned_trial_count"));
        v.put("trialCount", r.get("trial_count"));
        v.put("plannedCaseCount", r.get("planned_case_count"));
        v.put("executedCaseCount", r.get("executed_case_count"));
        v.put("skippedCaseCount", r.get("skipped_case_count"));
        v.put("summary", jsonb(r.get("summary")));
        v.put("resultDigest", r.get("result_digest"));
        v.put("errorMessage", r.get("error_message"));
        v.put("configHash", r.get("config_hash"));
        v.put("goldenSha256", r.get("golden_sha256"));
        v.put("goldenVersion", r.get("golden_version"));
        v.put("voided", r.get("voided"));
        v.put("voidReason", r.get("void_reason"));
        v.put("voidedBy", r.get("voided_by"));
        v.put("wallMs", r.get("wall_ms"));
        v.put("createdAt", r.get("created_at"));
        v.put("finishedAt", r.get("finished_at"));
        return v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    /**
     * 把 JDBC 取回的 JSONB 还原成普通 Java 对象。
     *
     * <p>PG 的 {@code jsonb} 列经 JdbcTemplate 查询返回的是 {@code org.postgresql.util.PGobject}
     * 而不是 String；若原样交给 Jackson，会被序列化成 {@code {"type":"jsonb","value":"{...}"}}
     * 这种壳对象，前端读到的 summary 就只剩 type/value 三个键。这里先把 PG 对象的 value 取出来
     * 再反序列化，字符串入参（手写 SQL 里 {@code summary::text} 的情况）也照旧支持。
     *
     * <p>刻意用反射而不是 {@code instanceof PGobject}：app 模块未直接依赖 pgjdbc（它只是传递依赖），
     * 编译期 import 会导致 {@code package org.postgresql.util does not exist}。用 duck typing
     * 判断"有 getValue():String 且类名含 PGobject"即可，不引入新依赖、也不误伤别的类型。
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

    private Map<String, Object> tierView(EvalTier t) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", t.getId());
        v.put("code", t.getCode());
        v.put("name", t.getName());
        v.put("description", t.getDescription());
        v.put("overrides", t.getOverrides());
        v.put("builtin", t.isBuiltin());
        v.put("enabled", t.isEnabled());
        v.put("sortOrder", t.getSortOrder());
        v.put("createdAt", t.getCreatedAt());
        v.put("updatedAt", t.getUpdatedAt());
        return v;
    }

    private Map<String, Object> experimentView(EvalExperiment e) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", e.getId());
        v.put("name", e.getName());
        v.put("experimentCodes", e.getExperimentCodes());
        v.put("llmProviderIds", e.getLlmProviderIds());
        v.put("includeNoLlm", e.isIncludeNoLlm());
        v.put("qaEnabled", e.isQaEnabled());
        v.put("repeat", e.getRepeat());
        v.put("warmup", e.getWarmup());
        v.put("splitFilter", e.getSplitFilter());
        v.put("isDefault", e.isDefault());
        v.put("createdAt", e.getCreatedAt());
        v.put("updatedAt", e.getUpdatedAt());
        return v;
    }

    // ============================== 权限 ==============================

    /** 读：必须是存在且启用的用户。<b>刻意不做 null → 1L 的默认身份兜底。</b> */
    private void requireViewer(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "缺少 X-User-Id 请求头：评测控制台不提供默认身份（无兜底账号）");
        }
        SysUser u = userMapper.selectById(userId);
        if (u == null || !Boolean.TRUE.equals(u.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "用户不存在或已停用：" + userId);
        }
    }

    /** 写：admin。改档位会改变所有后续评测的语义，比普通业务数据更敏感。 */
    private void requireConfig(Long userId) {
        requireViewer(userId);
        SysUser u = userMapper.selectById(userId);
        SysRole r = u == null ? null : roleMapper.selectById(u.getRoleId());
        if (r == null || !"admin".equals(r.getCode())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "仅系统管理员可修改评测档位与实验配置（eval:config 权限点落地后替换为动作级授权）");
        }
    }

    /**
     * run 的写操作（建单 / 取消）与配置写操作同级。项目当前只有菜单级权限，
     * 这里复用 requireConfig 的 admin 判定；动作级权限点落地后只换这个方法体。
     */
    private void requireAdmin(Long userId) {
        requireConfig(userId);
    }

    /** PG bigint[] 字面量；只用于"配置体检"查询，不参与轴展开。 */
    private static String longArrayLiteral(Set<Long> ids) {
        StringBuilder literal = new StringBuilder("{");
        int i = 0;
        for (Long id : ids) {
            if (i++ > 0) {
                literal.append(',');
            }
            literal.append(id);
        }
        return literal.append('}').toString();
    }

    // ============================== 入参转换 ==============================

    private static String str(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Boolean asBool(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(v).trim();
        if ("true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s)) {
            return Boolean.parseBoolean(s);
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "布尔字段取值非法：" + v);
    }

    private static Long asLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "整数字段取值非法：" + v);
        }
    }

    private static Integer asInt(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return (int) n.doubleValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "整数字段取值非法：" + v);
        }
    }

    private static Map<String, Object> asMap(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "overrides 必须是 JSON 对象");
    }

    private static List<String> asStringList(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof List<?> l) {
            List<String> out = new ArrayList<>(l.size());
            for (Object o : l) {
                out.add(o == null ? null : String.valueOf(o));
            }
            return out;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "experimentCodes 必须是字符串数组");
    }

    private static List<Long> asLongList(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof List<?> l) {
            List<Long> out = new ArrayList<>(l.size());
            for (Object o : l) {
                out.add(o instanceof Number n ? n.longValue() : Long.valueOf(String.valueOf(o).trim()));
            }
            return out;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "llmProviderIds 必须是数字数组");
    }
}
