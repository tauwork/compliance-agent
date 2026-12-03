package com.pcmvp.policy.eval;

import com.pcmvp.policy.eval.domain.EvalExperiment;
import com.pcmvp.policy.eval.domain.EvalTier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 实验配置（eval_experiment）读写 + 网格解析。
 *
 * <p>三个必须守住的语义：
 * <ol>
 *   <li><b>{@code experiment_codes = NULL} 表示"全部已启用档位"，是动态解析</b>，
 *       不是保存时的历史快照。所以 {@link #resolveTiers(EvalExperiment)} 必须每次查库，
 *       <b>不许加缓存</b>。</li>
 *   <li><b>引用完整性落在应用层</b>：数组列做不了外键（V21 已注释），
 *       保存时校验 code 必须存在于「未删除且启用」的 eval_tier，并点名是哪个 code。</li>
 *   <li><b>显式选择的档位不许被静默丢弃</b>：运行前若某个显式 code 已被停用/删除，
 *       直接 409，绝不少跑一档还出结论。</li>
 * </ol>
 *
 * <p>另：{@code llm_provider_ids} 必须指向 {@code sys_model_provider} 里
 * {@code model_type='LLM'} 的行。<b>这里刻意不用 ModelTypes.normalize()</b>——
 * 它把未知类型（含 null）一律归到 LLM，会让"填了 EMBEDDING 的 id"混进 LLM 维度。
 *
 * <p><b>只读红线</b>：本类只写 eval_experiment 自己的行；对 sys_model_provider
 * 仅 SELECT。
 */
@Service
public class EvalExperimentService {

    private static final Logger log = LoggerFactory.getLogger(EvalExperimentService.class);

    private static final String COLS = """
            id, name, experiment_codes, llm_provider_ids,
            include_no_llm, qa_enabled, repeat, warmup, split_filter, is_default,
            created_by, created_at, updated_at""";

    private static final Set<String> SPLITS = Set.of("dev", "heldout", "all");

    private final JdbcTemplate jdbc;
    private final EvalTierService tiers;

    public EvalExperimentService(JdbcTemplate jdbc, EvalTierService tiers) {
        this.jdbc = jdbc;
        this.tiers = tiers;
    }

    // ============================ 查询 ============================

    public List<EvalExperiment> list() {
        return jdbc.query("SELECT " + COLS + " FROM eval_experiment WHERE deleted = 0"
                + " ORDER BY is_default DESC, id", EXP_MAPPER);
    }

    public EvalExperiment get(Long id) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id 不能为空");
        }
        List<EvalExperiment> rows = jdbc.query("SELECT " + COLS
                + " FROM eval_experiment WHERE id = ? AND deleted = 0", EXP_MAPPER, id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "实验配置不存在或已删除：id=" + id);
        }
        return rows.get(0);
    }

    /** 取全局默认配置；没有则返回 null（调用方决定是报错还是引导去建一条）。 */
    public EvalExperiment getDefault() {
        List<EvalExperiment> rows = jdbc.query("SELECT " + COLS
                + " FROM eval_experiment WHERE is_default AND deleted = 0", EXP_MAPPER);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ============================ 写入 ============================

    /**
     * 新建实验配置。
     *
     * @param codes      null 或空数组都表示"全部已启用档位"（落库为 NULL）
     * @param llmIds     null = 未指定（全部启用 LLM）；空数组 = 明确零个 LLM（落库 '{}'）；非空 = 指定 LLM
     * @param isDefault  true 时在同一事务内先把其它行置 false（uk_eval_exp_default 兜底）
     */
    @Transactional
    public EvalExperiment create(String name, List<String> codes, List<Long> llmIds,
                                 Boolean includeNoLlm, Boolean qaEnabled,
                                 Integer repeat, Integer warmup, String splitFilter,
                                 Boolean isDefault, Long createdBy) {
        requireName(name);
        List<String> normCodes = normalizeCodes(codes);
        List<Long> normLlms = normalizeLlms(llmIds);
        checkExperimentCodes(normCodes);
        checkLlmProviders(normLlms);
        String split = requireSplit(splitFilter);
        int rep = requireRepeat(repeat);
        int wm = requireWarmup(warmup);
        boolean withNoLlm = includeNoLlm == null || includeNoLlm;
        checkGridNotEmpty(normLlms, withNoLlm);

        if (Boolean.TRUE.equals(isDefault)) {
            clearDefault(null);
        }
        try {
            Long id = jdbc.queryForObject("""
                    INSERT INTO eval_experiment
                      (name, experiment_codes, llm_provider_ids, include_no_llm, qa_enabled,
                       repeat, warmup, split_filter, is_default, created_by)
                    VALUES (?, ?::text[], ?::bigint[], ?, ?, ?, ?, ?, ?, ?)
                    RETURNING id
                    """, Long.class,
                    name.trim(), textArray(normCodes), longArray(normLlms),
                    withNoLlm, qaEnabled != null && qaEnabled, rep, wm, split,
                    isDefault != null && isDefault, createdBy);
            log.info("eval_experiment 新建 id={} name={} codes={} llms={} createdBy={}",
                    id, name, normCodes, normLlms, createdBy);
            return get(id);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "实验名称已存在：" + name);
        }
    }

    /**
     * 更新实验配置。语义与 {@link EvalTierService#update} 保持一致：
     * <ul>
     *   <li>传 {@code null} = 该字段不修改</li>
     *   <li>codes 传空数组 = 清空为 NULL（= 全部已启用档位）</li>
     *   <li>llmIds 传空数组 = 明确零个 LLM（落库 '{}'），<b>不是</b>回到"全部 LLM"</li>
     * </ul>
     * 这样"没传"、"想回到全部"和"想一个 LLM 都不要"三者不会混为一谈。
     */
    @Transactional
    public EvalExperiment update(Long id, String name, List<String> codes, List<Long> llmIds,
                                 Boolean includeNoLlm, Boolean qaEnabled,
                                 Integer repeat, Integer warmup, String splitFilter, Boolean isDefault) {
        EvalExperiment cur = get(id);
        requireName(name);

        boolean codesSet = codes != null;
        List<String> normCodes = codesSet ? normalizeCodes(codes) : null;
        if (codesSet) {
            checkExperimentCodes(normCodes);
        }
        boolean llmsSet = llmIds != null;
        List<Long> normLlms = llmsSet ? normalizeLlms(llmIds) : null;
        if (llmsSet) {
            checkLlmProviders(normLlms);
        }
        String split = splitFilter == null ? null : requireSplit(splitFilter);
        Integer rep = repeat == null ? null : requireRepeat(repeat);
        Integer wm = warmup == null ? null : requireWarmup(warmup);

        boolean withNoLlm = includeNoLlm == null ? cur.isIncludeNoLlm()
                : includeNoLlm;
        List<Long> effectiveLlms = llmsSet ? normLlms : cur.getLlmProviderIds();
        checkGridNotEmpty(effectiveLlms, withNoLlm);

        boolean wantDefault = isDefault != null && isDefault;
        if (wantDefault) {
            clearDefault(id);
        }
        try {
            jdbc.update("""
                    UPDATE eval_experiment SET
                      name = COALESCE(?, name),
                      experiment_codes = CASE WHEN ?::boolean THEN ?::text[] ELSE experiment_codes END,
                      llm_provider_ids = CASE WHEN ?::boolean THEN ?::bigint[] ELSE llm_provider_ids END,
                      include_no_llm = COALESCE(?, include_no_llm),
                      qa_enabled = COALESCE(?, qa_enabled),
                      repeat = COALESCE(?, repeat),
                      warmup = COALESCE(?, warmup),
                      split_filter = COALESCE(?, split_filter),
                      is_default = COALESCE(?, is_default)
                    WHERE id = ? AND deleted = 0
                    """,
                    trimToNull(name),
                    codesSet, textArray(normCodes),
                    llmsSet, longArray(normLlms),
                    includeNoLlm, qaEnabled, rep, wm, split,
                    isDefault, id);
            log.info("eval_experiment 更新 id={} name={}", id, cur.getName());
            return get(id);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "实验名称已存在：" + name);
        }
    }

    /** 逻辑删除。默认配置被删只 warn 不拦（删完没有默认，首次跑评测时会强制选一条）。 */
    public void softDelete(Long id) {
        EvalExperiment cur = get(id);
        if (cur.isDefault()) {
            log.warn("删除的是默认实验配置 id={} name={}；删除后将没有默认配置", id, cur.getName());
        }
        jdbc.update("UPDATE eval_experiment SET deleted = 1, is_default = FALSE WHERE id = ? AND deleted = 0", id);
        log.info("eval_experiment 逻辑删除 id={} name={}", id, cur.getName());
    }

    // ======================== 网格解析（执行器的唯一入口） ========================

    /**
     * 解析出本次 run 实际要跑的档位列表。
     *
     * <p>{@code experiment_codes == NULL} → 全部 enabled 且未删除的档位，按 sort_order；
     * 显式选择 → 按声明顺序返回，缺任何一个直接 409。
     *
     * <p><b>每次调用都查库，不要加缓存、不要在构造时快照。</b>
     * 缓存会让 NULL 的"动态解析"退化成"历史快照"，而这正是这个字段存在的原因。
     */
    public List<EvalTier> resolveTiers(EvalExperiment exp) {
        if (exp == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "实验配置为空，无法解析档位");
        }
        if (exp.getExperimentCodes() == null || exp.getExperimentCodes().isEmpty()) {
            List<EvalTier> all = tiers.list(Boolean.TRUE);
            if (all.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "没有任何已启用的档位，无法展开网格；请先在档位管理里启用至少一个档位");
            }
            return all;
        }
        // 必须复用 EvalTierService.list() 的映射，不要在这里另写一份 SELECT：
        // 这里曾漏掉 overrides 的赋值，导致显式选择的 E1–E6 全部拿到 null overrides，
        // resolveEffective 于是回落到环境默认值（SEARCH_MODE=legacy），六个档位跑出
        // 完全相同的结果——不报错、不告警，正是"看起来合理的假基线"。
        List<EvalTier> enabled = tiers.list(Boolean.TRUE);
        Map<String, EvalTier> byCode = new LinkedHashMap<>();
        for (EvalTier t : enabled) {
            byCode.put(t.getCode(), t);
        }
        List<EvalTier> found = new ArrayList<>();
        for (String code : exp.getExperimentCodes()) {
            EvalTier t = byCode.get(code);
            if (t != null) {
                found.add(t);
            }
        }

        Set<String> hit = new LinkedHashSet<>();
        for (EvalTier t : found) {
            hit.add(t.getCode());
        }
        List<String> missing = new ArrayList<>();
        for (String code : exp.getExperimentCodes()) {
            if (!hit.contains(code)) {
                missing.add(code);
            }
        }
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "实验「" + exp.getName() + "」引用的档位已停用或已删除：" + String.join("、", missing)
                            + "；请先启用/恢复这些档位，或修改实验配置（不接受静默少跑一档）");
        }
        // found 已按 experiment_codes 的声明顺序构建（不是 tiers.list 的 sort_order 顺序）。
        // ⚠ 不要改成直接返回 tiers.list 的结果：执行器按返回顺序给 trial 打
        //   experiment_label 编号，一旦顺序被改成表序，页面上勾选「E3、E1」和
        //   「E1、E3」会得到同一套编号，报告里的 label 与用户看到的顺序不一致，
        //   且跨 run 无法按 label 对齐。
        return found;
    }

    // ============================ 内部：校验 ============================

    private List<String> normalizeCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return null;
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String c : codes) {
            String v = c == null ? "" : c.trim();
            if (!v.matches("^[A-Za-z0-9_-]{1,16}$")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "档位编码非法：" + c + "（须匹配 ^[A-Za-z0-9_-]{1,16}$）");
            }
            if (!set.add(v)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "档位编码重复：" + v);
            }
        }
        return new ArrayList<>(set);
    }

    /**
     * null 保持 null（未指定 = 全部 LLM）；空数组保持空（明确零个 LLM，V25 起可落库）。
     * 只有非空数组才去重校验。把空数组归一成 null 会抹掉用户的明确选择，
     * 让"不勾任何 LLM"变成"跑全部 LLM"。
     */
    private List<Long> normalizeLlms(List<Long> llmIds) {
        if (llmIds == null) {
            return null;
        }
        if (llmIds.isEmpty()) {
            return new ArrayList<>();
        }
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        for (Long id : llmIds) {
            if (id == null || id <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "llm_provider_ids 含非法 id：" + id);
            }
            set.add(id);
        }
        return new ArrayList<>(set);
    }

    /** 引用完整性：code 必须存在于「未删除且启用」的档位；不存在的一次点名。 */
    private void checkExperimentCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return;
        }
        List<String> ok = jdbc.queryForList("""
                SELECT code FROM eval_tier WHERE deleted = 0 AND enabled AND code = ANY (?::text[])
                """, String.class, textArray(codes));
        if (ok.size() == codes.size()) {
            return;
        }
        Set<String> hit = new LinkedHashSet<>(ok);
        List<String> missing = new ArrayList<>();
        for (String c : codes) {
            if (!hit.contains(c)) {
                missing.add(c);
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "档位不存在、已删除或已停用：" + String.join("、", missing));
    }

    /**
     * llm_provider_ids 必须指向 sys_model_provider 里 model_type='LLM' 的行。
     * 刻意按原始字符串比较（upper 后等于 LLM），不用 ModelTypes.normalize——
     * 后者把未知类型/空类型归到 LLM，等于放行。
     */
    private void checkLlmProviders(List<Long> llmIds) {
        if (llmIds == null || llmIds.isEmpty()) {
            return;
        }
        List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, model_type, enabled FROM sys_model_provider WHERE id = ANY (?::bigint[])",
                longArray(llmIds));
        Set<Long> hit = new LinkedHashSet<>();
        List<String> bad = new ArrayList<>();
        for (java.util.Map<String, Object> r : rows) {
            Long id = ((Number) r.get("id")).longValue();
            hit.add(id);
            Object type = r.get("model_type");
            String t = type == null ? "" : String.valueOf(type).trim().toUpperCase(Locale.ROOT);
            if (!"LLM".equals(t)) {
                bad.add(id + "（model_type=" + (type == null ? "null" : type) + "，需要 LLM）");
            }
        }
        List<String> missing = new ArrayList<>();
        for (Long id : llmIds) {
            if (!hit.contains(id)) {
                missing.add(String.valueOf(id));
            }
        }
        List<String> problems = new ArrayList<>();
        if (!missing.isEmpty()) {
            problems.add("模型配置不存在：" + String.join("、", missing));
        }
        if (!bad.isEmpty()) {
            problems.add("不是 LLM 类型：" + String.join("、", bad));
        }
        if (!problems.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "llm_provider_ids 校验未通过：" + String.join("；", problems));
        }
        long disabled = rows.stream().filter(r -> !Boolean.TRUE.equals(r.get("enabled"))).count();
        if (disabled > 0) {
            log.warn("llm_provider_ids 中有 {} 个模型配置处于停用状态，对应 trial 会失败；"
                    + "若是有意停用，建议同时从实验里移除", disabled);
        }
    }

    /** 网格非空：没有 LLM 又不要"无 LLM"这一格 → 展开后 trial 数为 0。 */
    private void checkGridNotEmpty(List<Long> llmIds, boolean includeNoLlm) {
        if (includeNoLlm) {
            return;
        }
        if (llmIds != null && !llmIds.isEmpty()) {
            return; // 显式指定的 LLM，非空数组直接通过
        }
        if (llmIds != null) {
            // 明确零个 LLM（'{}'）且不要无 LLM 格 ⇒ 0 个 trial，必须拒绝，不能静默补格。
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "llm_provider_ids=[] 且 include_no_llm=false：网格会展开成 0 个 trial。"
                            + "请至少指定一个 LLM，或打开 include_no_llm 只跑无 LLM 档");
        }
        Long n = jdbc.queryForObject("""
                SELECT count(*) FROM sys_model_provider
                WHERE enabled AND upper(trim(model_type)) = 'LLM'
                """, Long.class);
        if (n == null || n == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "include_no_llm=false 且没有任何启用的 LLM 模型：网格会展开成 0 个 trial");
        }
    }

    private void clearDefault(Long exceptId) {
        jdbc.update("""
                UPDATE eval_experiment SET is_default = FALSE
                WHERE is_default AND deleted = 0 AND (?::bigint IS NULL OR id <> ?::bigint)
                """, exceptId, exceptId);
    }

    private void requireName(String name) {
        if (name != null && name.trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name 长度不得超过 64");
        }
        if (name != null && name.trim().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name 不能为空串");
        }
    }

    private String requireSplit(String split) {
        String v = split.trim().toLowerCase(Locale.ROOT);
        if (!SPLITS.contains(v)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "split_filter 只能是 dev / heldout / all，实际 " + split);
        }
        return v;
    }

    private int requireRepeat(Integer repeat) {
        int v = repeat == null ? 1 : repeat;
        if (v < 1 || v > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "repeat 允许区间 [1, 10]，实际 " + v);
        }
        return v;
    }

    private int requireWarmup(Integer warmup) {
        int v = warmup == null ? 3 : warmup;
        if (v < 0 || v > 10) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "warmup 允许区间 [0, 10]，实际 " + v);
        }
        return v;
    }

    // ============================ 内部：数组与映射 ============================

    /** null → SQL NULL；非 null → Postgres 数组字面量（元素已按正则收敛，无需转义）。 */
    private static String textArray(List<String> v) {
        return v == null ? null : "{" + String.join(",", v) + "}";
    }

    private static String longArray(List<Long> v) {
        if (v == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < v.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v.get(i));
        }
        return sb.append('}').toString();
    }

    private static List<String> readTextArray(Array a) {
        if (a == null) {
            return null;
        }
        try {
            String[] raw = (String[]) a.getArray();
            if (raw == null) {
                return List.of();
            }
            List<String> out = new ArrayList<>(raw.length);
            for (String s : raw) {
                out.add(s);
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("读取 experiment_codes 失败", e);
        }
    }

    private static List<Long> readLongArray(Array a) {
        if (a == null) {
            return null;
        }
        try {
            Object[] raw = (Object[]) a.getArray();
            if (raw == null) {
                return List.of();
            }
            List<Long> out = new ArrayList<>(raw.length);
            for (Object o : raw) {
                out.add(o == null ? null : ((Number) o).longValue());
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("读取 llm_provider_ids 失败", e);
        }
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private final RowMapper<EvalExperiment> EXP_MAPPER = (rs, i) -> {
        EvalExperiment e = new EvalExperiment();
        e.setId(rs.getLong("id"));
        e.setName(rs.getString("name"));
        e.setExperimentCodes(readTextArray(rs.getArray("experiment_codes")));
        e.setLlmProviderIds(readLongArray(rs.getArray("llm_provider_ids")));
        e.setIncludeNoLlm(rs.getBoolean("include_no_llm"));
        e.setQaEnabled(rs.getBoolean("qa_enabled"));
        e.setRepeat(rs.getInt("repeat"));
        e.setWarmup(rs.getInt("warmup"));
        e.setSplitFilter(rs.getString("split_filter"));
        e.setDefault(rs.getBoolean("is_default"));
        e.setCreatedBy(rs.getObject("created_by", Long.class));
        e.setCreatedAt(rs.getObject("created_at", java.time.OffsetDateTime.class));
        e.setUpdatedAt(rs.getObject("updated_at", java.time.OffsetDateTime.class));
        return e;
    };
}
