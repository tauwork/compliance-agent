package com.pcmvp.policy.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.eval.domain.EvalTier;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 档位（eval_tier）读写与 <b>overrides 守门</b>。
 *
 * <p>本类的 {@link #validateOverrides(Map)} 是整个评测面唯一一处"把不可信 JSON
 * 变成检索参数"的地方，因此它承担四类拦截：
 * <ol>
 *   <li><b>键名白名单</b>：只接受 {@link #ALLOWED_ORDER} 里的 18 个键，
 *       拼错/多余键一律报错并列出该键名（不做"忽略未知键"——静默忽略会让
 *       调用方以为参数生效了，实测跑出的结论是假的）。</li>
 *   <li><b>请求级禁项</b>：SSRF / 模型身份 / 实例级状态 / 自由文本注入，
 *       见 {@link #FORBIDDEN}，拒绝并给出理由。</li>
 *   <li><b>类型与取值范围</b>：报"字段 + 实际值 + 允许区间"三要素。</li>
 *   <li><b>组合约束</b>：{@code gateMode=on} 且 rerank 实际关闭 → 拒绝。</li>
 * </ol>
 *
 * <p>另有两处只 warn 不拦（日志留痕，靠审计侧兜）：
 * {@code gateThreshold <= 0}（等价关门禁，应受 eval:gate:ablation 权限管制，
 * 但当前项目只有菜单级权限点，落地后改为拦截）；
 * {@code hnswEfSearch < kParts}（运行时被 {@code max()} 兜住，不构成失败，
 * 但声明的值与实际生效值不一致，会影响复现口径）。
 *
 * <p><b>只读红线</b>：本类只写 eval_tier 自己的行，对被测对象（policy_* /
 * 检索配置单例）零写入。
 */
@Service
public class EvalTierService {

    private static final Logger log = LoggerFactory.getLogger(EvalTierService.class);

    /**
     * 允许请求级覆盖的 18 个键，顺序用于报错提示。
     *
     * <p><b>这里只是委托，不是定义</b>：18 键的定义在 {@link SearchParams#KEY_ORDER}——
     * 本类是校验者，{@code SearchParams} 是定义者，校验者依赖定义者，不反过来。
     * 保留这两个公开常量名是为了不动本类 30 多处引用与报错文案；新增/删除键时改
     * {@code SearchParams.KEY_ORDER}（并同步为 record 加 component 与 {@code valueOf} 分支），
     * 不要在这里加。
     */
    public static final List<String> ALLOWED_ORDER = SearchParams.KEY_ORDER;

    public static final Set<String> ALLOWED = SearchParams.KEYS;

    /** 禁止出现在档位 overrides 中的键 + 理由。带顺序，便于前端原样展示。 */
    public static final Map<String, String> FORBIDDEN = forbiddenRules();

    private static final String COLS = """
            id, code, name, description, overrides::text AS overrides_json,
            builtin, enabled, sort_order, created_by, created_at, updated_at""";

    /**
     * 四个枚举键的白名单：{@link SearchParams#MODES} 等的<b>直接委托</b>（引用同一个对象）。
     *
     * <p><b>本类不持有这四份字面量</b>。它们是"合法取值"的<b>校验者</b>，
     * 定义方在 {@code SearchParams}——同一条规矩已经在 {@link #ALLOWED_ORDER} 上用过一次：
     * 校验者依赖定义者，不反过来。
     *
     * <p><b>为什么必须收口</b>：校验侧与运行侧各存一份字面量时，失效方式是"静默"的——
     * 有人往校验白名单里加了 {@code "partial"}，校验通过、落库成功，
     * 而运行侧的 {@code normalizedGateMode()} 不认识它，直接归成 {@code off}，
     * <b>没有任何日志</b>。这与 {@code hnswIterativeScan} 上刚修掉的那个谎是同一个缺陷的三份拷贝；
     * {@link #ENUM_MODE} 是第四份，曾漏网（加 {@code "legacy_v2"} → {@code hybrid()} 返回 false →
     * 报告写 legacy、配置写 legacy_v2，两边都不报错）。
     *
     * <p><b>为什么是 {@code List} 而不是拼好的 {@code "off|shadow|on"}</b>：
     * 只有两边是同一个引用，测试才能用 {@code assertSame} 断言"单源"。
     * 若在这里存 {@code String.join("|", ...)} 的结果，那是一份内容相等的新对象，
     * {@code assertSame} 断不了，{@code assertEquals} 又拦不住"两份独立字面量写法相同"的情形——
     * 这正是 {@code KEY_ORDER} 收口时踩过的坑。报错文案在 {@link #oneOf} 里用
     * {@code String.join("|", ...)} 拼，与收口前的字符串逐字相同（有测试逐字断言）。
     *
     * <p>包级可见（不是 {@code private}）：为了让同包的
     * {@code EvalTierEnumSingleSourceTest} 能 {@code assertSame}。公开它们没有好处，
     * 外部要"合法取值"应该去 {@code SearchParams} 拿。
     */
    static final List<String> ENUM_MODE = SearchParams.MODES;

    static final List<String> ENUM_FUSION = SearchParams.FUSION_MODES;

    static final List<String> ENUM_GATE = SearchParams.GATE_MODES;

    static final List<String> ENUM_ITERATIVE = SearchParams.ITERATIVE_SCAN_VALUES;

    private final JdbcTemplate jdbc;
    private final SearchProperties props;
    private final ObjectMapper json;

    public EvalTierService(JdbcTemplate jdbc, SearchProperties props, ObjectMapper json) {
        this.jdbc = jdbc;
        this.props = props;
        this.json = json;
    }

    // ============================ 查询 ============================

    /** @param enabledOnly true=只要启用；null/false=全部未删除。执行器只应该用 true。 */
    public List<EvalTier> list(Boolean enabledOnly) {
        String sql = "SELECT " + COLS + " FROM eval_tier WHERE deleted = 0"
                + (Boolean.TRUE.equals(enabledOnly) ? " AND enabled" : "")
                + " ORDER BY sort_order, id";
        return jdbc.query(sql, TIER_MAPPER);
    }

    public EvalTier get(Long id) {
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id 不能为空");
        }
        List<EvalTier> rows = jdbc.query("SELECT " + COLS
                + " FROM eval_tier WHERE id = ? AND deleted = 0", TIER_MAPPER, id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "档位不存在或已删除：id=" + id);
        }
        return rows.get(0);
    }

    /** 按 code 取（执行器侧使用）。已停用/已删除均视为不存在。 */
    public EvalTier getEnabledByCode(String code) {
        List<EvalTier> rows = jdbc.query("SELECT " + COLS
                + " FROM eval_tier WHERE code = ? AND deleted = 0 AND enabled", TIER_MAPPER, code);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ============================ 写入 ============================

    /**
     * 新建档位。<b>一律 builtin=false</b>：内置档位只能来自迁移脚本，
     * 不允许接口造出"伪内置"（否则删不掉、也不敢改，形成死配置）。
     *
     * @param overrides 可为 null（= 完全走环境默认）
     */
    public EvalTier create(String code, String name, String description,
                           Map<String, Object> overrides, Boolean enabled,
                           Integer sortOrder, Long createdBy) {
        requireCode(code);
        requireName(name);
        requireDescription(description);
        validateOverrides(overrides);

        try {
            Long id = jdbc.queryForObject("""
                    INSERT INTO eval_tier (code, name, description, overrides, builtin, enabled, sort_order, created_by)
                    VALUES (?, ?, ?, ?::jsonb, FALSE, ?, ?, ?)
                    RETURNING id
                    """, Long.class,
                    code.trim(), name.trim(), trimToNull(description), toJson(overrides),
                    enabled == null || enabled, sortOrder == null ? 100 : sortOrder, createdBy);
            log.info("eval_tier 新建 id={} code={} createdBy={}", id, code, createdBy);
            return get(id);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "档位编码已存在：" + code);
        }
    }

    /**
     * 更新档位。
     * <p>传 null 表示"该字段不修改"；overrides 传空 Map 表示清空。
     * <p><b>code 不可改</b>：它被 eval_experiment.experiment_codes 与
     * eval_trial.experiment_label 引用，改名等于断引用。
     * <p><b>内置档位的 overrides 不可改</b>：E6 这个名字必须在所有 run 之间指代
     * 同一组参数，否则跨 run 的结论不可比（历史 run 已有 config_snapshot 自保，
     * 但"名字的含义"会漂移）。需要新参数请复制成新档位。
     */
    public EvalTier update(Long id, String name, String description,
                           Map<String, Object> overrides, Boolean enabled, Integer sortOrder) {
        EvalTier cur = get(id);
        if (overrides != null) {
            if (cur.isBuiltin()) {
                // 注意：这是业务规则，不是权限问题。报错要直接给出"该怎么做"，
                // 否则用户第一反应是"我是不是没权限"，然后去找管理员要权限。
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "内置档位 " + cur.getCode() + " 的参数（overrides）是冻结的："
                                + "历史评测报告里 experiment_label=" + cur.getCode()
                                + " 必须永远指代同一组参数。若要改参数，请在页面上「新建档位」"
                                + "（复制 " + cur.getCode() + " 后修改），再用新档位建实验；"
                                + "这不是权限问题，给管理员授权也不会放开。");
            }
            validateOverrides(overrides);
        }
        requireName(name);

        jdbc.update("""
                UPDATE eval_tier SET
                  name = COALESCE(?, name),
                  description = COALESCE(?, description),
                  overrides = COALESCE(?::jsonb, overrides),
                  enabled = COALESCE(?, enabled),
                  sort_order = COALESCE(?, sort_order)
                WHERE id = ? AND deleted = 0
                """,
                trimToNull(name), description == null ? null : trimToNull(description),
                overrides == null ? null : toJson(overrides),
                enabled, sortOrder, id);
        log.info("eval_tier 更新 id={} code={}", id, cur.getCode());
        return get(id);
    }

    /**
     * 逻辑删除。
     * <p>内置档位拒绝删除（它们是被引用的基线）；被实验引用的档位拒绝删除，
     * 否则实验在下一次 resolveTiers 时会静默少一档。
     */
    public void softDelete(Long id) {
        EvalTier cur = get(id);
        if (cur.isBuiltin()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "内置档位 " + cur.getCode() + " 不可删除；如需停用请置 enabled=false");
        }
        List<String> refs = jdbc.queryForList("""
                SELECT name FROM eval_experiment
                WHERE deleted = 0 AND experiment_codes IS NOT NULL AND ? = ANY (experiment_codes)
                ORDER BY id
                """, String.class, cur.getCode());
        if (!refs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "档位 " + cur.getCode() + " 仍被实验引用，无法删除：" + String.join("、", refs));
        }
        jdbc.update("UPDATE eval_tier SET deleted = 1 WHERE id = ? AND deleted = 0", id);
        log.info("eval_tier 逻辑删除 id={} code={}", id, cur.getCode());
    }

    // ====================== overrides 守门（核心） ======================

    /**
     * 校验一组请求级检索参数覆盖，不通过直接 400。
     * <p>校验通过时可能有 warn（见类注释），通过 {@code log.warn} 留痕后照常落库。
     */
    public void validateOverrides(Map<String, Object> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return;
        }
        List<String> errors = new ArrayList<>();

        // (1)+(2) 键名：禁项优先，理由是给人看的，比"未知键"信息量大
        for (String key : overrides.keySet()) {
            if (key == null || key.isBlank()) {
                errors.add("存在空键名");
                continue;
            }
            String why = FORBIDDEN.get(key);
            if (why != null) {
                errors.add("禁止请求级覆盖 `" + key + "`：" + why);
            } else if (!ALLOWED.contains(key)) {
                errors.add("未知参数 `" + key + "`（不在允许清单内，注意是 camelCase 且大小写敏感）；允许的键："
                        + String.join(", ", ALLOWED_ORDER));
            }
        }
        // 键名错就先返回，避免类型错误把键名问题埋掉
        if (!errors.isEmpty()) {
            throw badRequest(errors);
        }

        // (3) 类型与取值范围
        for (Map.Entry<String, Object> e : overrides.entrySet()) {
            checkTypeAndRange(e.getKey(), e.getValue(), errors);
        }
        if (!errors.isEmpty()) {
            throw badRequest(errors);
        }

        // (4) 组合约束：全部用在"本次合并后实际生效"的值上判，不看键在不在
        Map<String, Object> eff = resolveEffective(overrides);
        boolean rerank = Boolean.TRUE.equals(eff.get("rerankEnabled"));
        String gate = String.valueOf(eff.get("gateMode")).trim().toLowerCase(Locale.ROOT);

        if ("on".equals(gate) && !rerank) {
            errors.add("禁止组合 `gateMode=on` + `rerankEnabled=false`："
                    + "gate 读的是 rerank 分数，rerank 关闭时 gate 分支根本不会被调用，"
                    + "该组合下门禁是死代码，实验结论可由代码直接推出、不构成实验。"
                    + "要验证门禁请同时开 rerank；要验证无门禁请用 gateMode=off。");
        }
        if (!overrides.containsKey("rerankEnabled") && "on".equals(gate)) {
            log.warn("eval_tier overrides 未声明 rerankEnabled，已按环境默认值 {} 判定 gate 组合约束；"
                    + "建议在档位里显式写出全部参与判定的键，否则同一档位在不同环境下可能一过一拒",
                    props.isRerankEnabled());
        }
        if (!errors.isEmpty()) {
            throw badRequest(errors);
        }

        // ---- 只 warn 不拦（权限点/复现口径问题）----
        for (String w : warnOverrides(overrides)) {
            log.warn(w);
        }
    }

    /**
     * 只提示不拦截的问题（现状：两条）。抽成公开方法是为了让页面预览
     * （GET /api/eval/tiers/{id}/effective）能把同一套提示原样展示出来——
     * 否则用户只能在日志里看到"这一档其实有问题"。
     */
    public List<String> warnOverrides(Map<String, Object> overrides) {
        List<String> warns = new ArrayList<>();
        Map<String, Object> eff = resolveEffective(overrides);
        double threshold = ((Number) eff.get("gateThreshold")).doubleValue();
        if (threshold <= 0d) {
            // TODO 权限点落地后改为拦截：gateThreshold<=0 等价于关闭门禁，
            //  应要求 eval:gate:ablation 权限（当前 sys_role_menu 只有菜单级，无法承载）。
            warns.add("gateThreshold=" + threshold + " <= 0，等价于关闭门禁；"
                    + "本次仅记录不拦截（eval:gate:ablation 权限点落地后改为拦截）");
        }
        if (Boolean.TRUE.equals(eff.get("semanticEnabled"))) {
            int kSem = ((Number) eff.get("semanticTopK")).intValue();
            int parts = Math.max(1, ((Number) eff.get("partsPerChunkFactor")).intValue());
            int kParts = kSem * parts * 2;
            int ef = ((Number) eff.get("hnswEfSearch")).intValue();
            if (ef < kParts) {
                warns.add("hnswEfSearch=" + ef + " < kParts=" + kParts
                        + "（semanticTopK=" + kSem + " × partsPerChunkFactor=" + parts + " × 2）；"
                        + "运行时会取 max(ef_search, kParts) 兜住，不会欠召回，"
                        + "但声明的值与实际生效值不一致，config_snapshot 须按 resolveEffective() 记录");
            }
        }
        return warns;
    }

    /**
     * 把"档位 overrides + SearchProperties 环境值"合并成 18 个键的完整生效参数。
     * <p>执行器写 eval_run.config_snapshot 必须用本方法的返回值，不能直接存
     * overrides：overrides 里缺的键在运行时是落到环境默认值上的，只存 overrides
     * 会让同一个 run 的 config_snapshot 无法自证"当时到底跑的是什么"。
     */
    public Map<String, Object> resolveEffective(Map<String, Object> overrides) {
        Map<String, Object> o = overrides == null ? Map.of() : overrides;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", str(o, "mode", props.getMode()));
        m.put("lexicalEnabled", bool(o, "lexicalEnabled", props.isLexicalEnabled()));
        m.put("semanticEnabled", bool(o, "semanticEnabled", props.isSemanticEnabled()));
        m.put("structuredEnabled", bool(o, "structuredEnabled", props.isStructuredEnabled()));
        m.put("fusionMode", str(o, "fusionMode", props.getFusionMode()));
        m.put("rerankEnabled", bool(o, "rerankEnabled", props.isRerankEnabled()));
        m.put("gateMode", str(o, "gateMode", props.getGateMode()));
        m.put("gateThreshold", num(o, "gateThreshold", props.getGateThreshold()));
        m.put("gateRequireIntentUnmatchable",
                bool(o, "gateRequireIntentUnmatchable", props.isGateRequireIntentUnmatchable()));
        m.put("rrfK", intv(o, "rrfK", props.getRrfK()));
        m.put("topK", intv(o, "topK", props.getTopK()));
        m.put("lexicalTopK", intv(o, "lexicalTopK", props.getLexicalTopK()));
        m.put("semanticTopK", intv(o, "semanticTopK", props.getSemanticTopK()));
        m.put("structuredTopK", intv(o, "structuredTopK", props.getStructuredTopK()));
        m.put("rerankTopK", intv(o, "rerankTopK", props.getRerankTopK()));
        m.put("partsPerChunkFactor", intv(o, "partsPerChunkFactor", props.getPartsPerChunkFactor()));
        m.put("hnswEfSearch", intv(o, "hnswEfSearch", props.getHnswEfSearch()));
        m.put("hnswIterativeScan", str(o, "hnswIterativeScan", props.getHnswIterativeScan()));
        return m;
    }

    // ============================ 内部：类型与区间 ============================

    private void checkTypeAndRange(String key, Object raw, List<String> errors) {
        switch (key) {
            case "mode" -> oneOf(key, raw, ENUM_MODE, errors);
            case "fusionMode" -> oneOf(key, raw, ENUM_FUSION, errors);
            case "gateMode" -> oneOf(key, raw, ENUM_GATE, errors);
            case "hnswIterativeScan" -> oneOf(key, raw, ENUM_ITERATIVE, errors);
            case "lexicalEnabled", "semanticEnabled", "structuredEnabled",
                 "rerankEnabled", "gateRequireIntentUnmatchable" -> asBool(key, raw, errors);
            case "rrfK" -> rangeInt(key, asInt(key, raw, errors), 1, 1000, errors);
            case "topK", "lexicalTopK", "semanticTopK", "structuredTopK", "rerankTopK" ->
                    rangeInt(key, asInt(key, raw, errors), 1, 1000, errors);
            case "partsPerChunkFactor" -> rangeInt(key, asInt(key, raw, errors), 1, 10, errors);
            case "hnswEfSearch" -> rangeInt(key, asInt(key, raw, errors), 1, 5000, errors);
            case "gateThreshold" -> {
                Double v = asDouble(key, raw, errors);
                if (v == null) {
                    return;
                }
                if (!Double.isFinite(v)) {
                    errors.add("`gateThreshold` 必须是有限数，实际 " + raw);
                } else if (v > 0.95d) {
                    // 下界不拦（<=0 只 warn，见 validateOverrides），上界必拦：
                    // 阈值 >0.95 会让门禁几乎恒拦，等价于"全拒"，是废实验。
                    errors.add("`gateThreshold` 超出允许区间 (0, 0.95]，实际 " + v
                            + "；如需 >0.95 请说明这是否还是「门禁」实验");
                }
            }
            default -> errors.add("未知参数 `" + key + "`");
        }
    }

    /**
     * 枚举校验。{@code allowed} 是合法取值的有序列表——<b>必须是引用（{@code SearchParams.X}），
     * 不能是这里的字面量</b>，理由见 {@link #ENUM_FUSION} 的注释。
     *
     * <p>报错文案 {@code "允许 " + String.join("|", allowed)} 与收口前逐字一致
     * （{@code "允许 off|shadow|on"}）：报错是前端直接展示给人看的，
     * <b>列表顺序就是文案顺序</b>，重排列表等于改文案。有测试逐字断言这条。
     */
    private void oneOf(String key, Object raw, List<String> allowed, List<String> errors) {
        String v = raw == null ? null : String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if (v == null || !allowed.contains(v)) {
            errors.add("`" + key + "` 取值非法，实际 " + describe(raw) + "，允许 " + String.join("|", allowed));
        }
    }

    private Boolean asBool(String key, Object raw, List<String> errors) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            String v = s.trim().toLowerCase(Locale.ROOT);
            if ("true".equals(v)) {
                return Boolean.TRUE;
            }
            if ("false".equals(v)) {
                return Boolean.FALSE;
            }
        }
        errors.add("`" + key + "` 必须是布尔，实际 " + describe(raw));
        return null;
    }

    private Integer asInt(String key, Object raw, List<String> errors) {
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            if (d != Math.rint(d) || Double.isInfinite(d)) {
                errors.add("`" + key + "` 必须是整数，实际 " + describe(raw));
                return null;
            }
            return (int) d;
        }
        if (raw instanceof String s && s.trim().matches("[+-]?\\d{1,9}")) {
            return Integer.parseInt(s.trim());
        }
        errors.add("`" + key + "` 必须是整数，实际 " + describe(raw));
        return null;
    }

    private Double asDouble(String key, Object raw, List<String> errors) {
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignore) {
                // 落到下面统一报错
            }
        }
        errors.add("`" + key + "` 必须是数字，实际 " + describe(raw));
        return null;
    }

    private void rangeInt(String key, Integer v, int min, int max, List<String> errors) {
        if (v != null && (v < min || v > max)) {
            errors.add("`" + key + "` 超出允许区间 [" + min + ", " + max + "]，实际 " + v);
        }
    }

    private static String describe(Object raw) {
        if (raw == null) {
            return "null";
        }
        String s = String.valueOf(raw);
        return raw instanceof String ? "\"" + s + "\"" : s + "（" + raw.getClass().getSimpleName() + "）";
    }

    private static ResponseStatusException badRequest(List<String> errors) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "overrides 校验未通过：" + String.join("；", errors));
    }

    // ============================ 内部：合并取值 ============================

    private static String str(Map<String, Object> o, String k, String def) {
        Object v = o.get(k);
        return v == null ? def : String.valueOf(v).trim();
    }

    private static boolean bool(Map<String, Object> o, String k, boolean def) {
        Object v = o.get(k);
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof String s && ("true".equalsIgnoreCase(s.trim()) || "false".equalsIgnoreCase(s.trim()))) {
            return Boolean.parseBoolean(s.trim());
        }
        return def;
    }

    private static int intv(Map<String, Object> o, String k, int def) {
        Object v = o.get(k);
        if (v instanceof Number n) {
            return (int) n.doubleValue();
        }
        if (v instanceof String s && s.trim().matches("[+-]?\\d{1,9}")) {
            return Integer.parseInt(s.trim());
        }
        return def;
    }

    private static double num(Map<String, Object> o, String k, double def) {
        Object v = o.get(k);
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        if (v instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException ignore) {
                return def;
            }
        }
        return def;
    }

    // ============================ 内部：杂项 ============================

    private void requireCode(String code) {
        if (code == null || !code.trim().matches("^[A-Za-z0-9_-]{1,16}$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "code 必须匹配 ^[A-Za-z0-9_-]{1,16}$（与 eval_tier 的 CHECK 一致），实际 " + code);
        }
    }

    private void requireName(String name) {
        if (name != null && name.trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name 长度不得超过 64");
        }
    }

    private void requireDescription(String description) {
        if (description != null && description.length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "description 长度不得超过 255");
        }
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private String toJson(Map<String, Object> overrides) {
        if (overrides == null) {
            return "{}";
        }
        try {
            return json.writeValueAsString(overrides);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "overrides 无法序列化为 JSON：" + e.getMessage());
        }
    }

    private Map<String, Object> fromJson(String text) {
        if (text == null || text.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> m = json.readValue(text, new TypeReference<Map<String, Object>>() {
            });
            return m == null ? new LinkedHashMap<>() : m;
        } catch (Exception e) {
            throw new IllegalStateException("eval_tier.overrides 不是合法 JSON：" + text, e);
        }
    }

    private final RowMapper<EvalTier> TIER_MAPPER = (rs, i) -> {
        EvalTier t = new EvalTier();
        t.setId(rs.getLong("id"));
        t.setCode(rs.getString("code"));
        t.setName(rs.getString("name"));
        t.setDescription(rs.getString("description"));
        t.setOverrides(fromJson(rs.getString("overrides_json")));
        t.setBuiltin(rs.getBoolean("builtin"));
        t.setEnabled(rs.getBoolean("enabled"));
        t.setSortOrder(rs.getInt("sort_order"));
        t.setCreatedBy(rs.getObject("created_by", Long.class));
        t.setCreatedAt(rs.getObject("created_at", java.time.OffsetDateTime.class));
        t.setUpdatedAt(rs.getObject("updated_at", java.time.OffsetDateTime.class));
        return t;
    };

    private static Map<String, String> forbiddenRules() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("embeddingBaseUrl",
                "SSRF：请求级改地址可让评测把内网当靶场，并可能把 query/语料外带到任意主机");
        m.put("rerankBaseUrl", "SSRF：同上，rerank 侧同样会发出带正文的请求");
        m.put("userDict", "实例级全局状态：改了会影响并发中的普通请求（串味），不是请求级参数");
        m.put("defaultDim", "模型身份：与已入库向量维度绑定，改它可以绕过维度校验，必然串味");
        m.put("defaultMaxTokens", "决定 splitter_ver 切分粒度，改了等于换语料，不是「检索形状」");
        m.put("embeddingBatchSize", "后台 worker 批量配置：不影响检索形状，却会压垮/拖慢向量化队列");
        m.put("workerEnabled", "后台任务开关：非请求级，且会改变系统状态");
        m.put("workerDelayMs", "后台任务配置：非请求级");
        m.put("workerInitialDelayMs", "后台任务配置：非请求级");
        m.put("textBackfillOnStartup", "启动期写库行为：与「评测对被测对象只读」直接冲突");
        m.put("queryPrefix",
                "特批项：会同时改变 query 侧指令，破坏与 passage 的指令对称性，且属自由文本注入面；"
                        + "须走 eval:config:env 特批并锁死整个 run 内恒定，不随档位下发");
        return java.util.Collections.unmodifiableMap(m);
    }
}
