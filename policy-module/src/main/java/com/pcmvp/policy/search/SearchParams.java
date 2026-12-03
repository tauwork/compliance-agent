package com.pcmvp.policy.search;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 检索参数的不可变值对象（18 个字段，与 {@link SearchProperties} 的 camelCase 字段一一对应）。
 *
 * <p>存在的理由：{@code SearchProperties} 是 Spring 单例，一次请求改了它就会串到所有并发请求。
 * 评测需要"同一进程内用不同参数跑 E1–E6"，所以把参数**从单例里摘出来**按调用传递。
 *
 * <p>两个入口：
 * <ul>
 *   <li>{@link #of(SearchProperties)} —— 全量复制，用于"不传覆盖"的默认路径；</li>
 *   <li>{@link #with(Map)} —— 应用覆盖，返回新实例。</li>
 * </ul>
 *
 * <p><b>职责边界（重要）</b>：{@code with()} 只管**键名与类型**，不管取值范围。
 * 范围校验（{@code gateThreshold ∈ (0,0.95]}、{@code rrfK ∈ [1,1000]} 等）在
 * {@code EvalTierService.validateOverrides} 里做。两处都做会让"到底信哪一份"变成悬案，
 * 而范围规则是会随实验设计变的（比如阈值带已经被改过一次）。
 *
 * <p><b>但类型校验不能省</b>：{@code validateOverrides} 只覆盖 UI 保存路径，
 * 直接调 API 的调用方会绕过它。这里对未知键、类型不符、int 字段收到 {@code 3.5}
 * 一律抛 {@link IllegalArgumentException}——<b>不静默忽略、不截断</b>。
 * 静默忽略会让调用方以为参数生效了，实测结论是假的；截断会让 3.5 变成 3，没人知道。
 *
 * <p><b>规矩一（归一化）：凡"原文 ≠ 生效值"的键，归一化只能有一个实现，就在本类。</b>
 * 必须提供 {@code normalizedXxx()} 方法；消费端调它，{@link #resolvedView()} 也调它。
 * 消费端<b>不得</b>自行 {@code trim()} / {@code equalsIgnoreCase()} / 写死兜底值——
 * 一旦各写一份，改一处忘一处，就会出现"档位配的是 X、运行时按 Y、报告写 Z"。
 * 目前满足这条的有四个：{@link #hybrid()}、{@link #fusionRrf()}、
 * {@link #normalizedGateMode()}、{@link #normalizedHnswIterativeScan()}，
 * 它们<b>正是</b> {@link #resolvedView()} 的完整覆盖集，两个集合必须保持一致。
 *
 * <p><b>规矩二（白名单）：枚举型键的"合法取值"也只在这里定义。</b>
 * {@link #KEY_ORDER} / {@link #KEYS} 是"18 个键构成的形状"的唯一来源；
 * {@link #MODES}、{@link #FUSION_MODES}、{@link #GATE_MODES}、{@link #ITERATIVE_SCAN_VALUES}
 * 是四个枚举键"允许配什么"的唯一来源，{@code EvalTierService} 的
 * {@code ALLOWED_ORDER} / {@code ALLOWED} 与四个 {@code ENUM_*} 全部是<b>引用委托</b>。
 *
 * <p><b>规矩一与规矩二是两件事，别混成一条</b>：归一化回答"运行时实际按什么跑"，
 * 白名单回答"允不允许配这个值"。前者是方法（{@code normalizedXxx()}），后者是常量组；
 * 但它们的失效方式是同一个——校验侧放行、运行侧不认识、没有任何日志。
 * 所以两半都得收口，缺一半这条链还是漏的。
 *
 * <p><b>非法值返回什么，三个方法各不相同，这是有意的，不要为了整齐统一：</b>
 * <ul>
 *   <li>{@link #normalizedGateMode()} → {@code "off"}：门禁有安全默认（关）；
 *       且 {@code EvidenceGate} 直接拿返回值做 {@code "off".equals(...)} 判断，
 *       这里返回 {@code null} 只是把 NPE 风险往后传。</li>
 *   <li>{@link #normalizedHnswIterativeScan()} → {@code null}：表示"不发 SET"，交给数据库会话默认值。
 *       这一项不存在"更安全的默认值"可以代替——写 {@code off} 等于我们替 DBA 改了库的配置。</li>
 *   <li>{@link #fusionRrf()} → {@code false}：退回单路检索（不做融合），这是 boolean 值域里唯一能表达"降级"的取值。</li>
 * </ul>
 * 三个都是"降级到最小行为"，只是最小行为本身长得不一样。
 */
public record SearchParams(
        String mode,
        boolean lexicalEnabled,
        boolean semanticEnabled,
        boolean structuredEnabled,
        String fusionMode,
        boolean rerankEnabled,
        String gateMode,
        double gateThreshold,
        boolean gateRequireIntentUnmatchable,
        int rrfK,
        int topK,
        int lexicalTopK,
        int semanticTopK,
        int structuredTopK,
        int rerankTopK,
        int partsPerChunkFactor,
        int hnswEfSearch,
        String hnswIterativeScan) {

    /**
     * 18 个键的<b>定义</b>：顺序即规范顺序（报错提示、落库 JSON、快照全部按这个顺序）。
     *
     * <p><b>语义归属在这里</b>，不在 {@code EvalTierService}：本类才是"这 18 个键构成的形状"
     * 的定义者，{@code EvalTierService} 只是校验者。校验者依赖定义者，不反过来——
     * 所以 {@code EvalTierService.ALLOWED_ORDER} 是 {@code = SearchParams.KEY_ORDER} 的委托，
     * 而不是反过来。想知道"一共有几个键、按什么顺序"，只看这一处。
     */
    public static final List<String> KEY_ORDER = List.of(
            "mode", "lexicalEnabled", "semanticEnabled", "structuredEnabled", "fusionMode",
            "rerankEnabled", "gateMode", "gateThreshold", "gateRequireIntentUnmatchable",
            "rrfK", "topK", "lexicalTopK", "semanticTopK", "structuredTopK", "rerankTopK",
            "partsPerChunkFactor", "hnswEfSearch", "hnswIterativeScan");

    /** {@link #KEY_ORDER} 的集合视图，用于白名单判定（{@code contains} 是 O(1)）。 */
    public static final Set<String> KEYS = Set.copyOf(KEY_ORDER);

    /** {@code mode} 的"走 legacy 单路"取值。抽成常量是为了让 {@link #MODES} 与 {@link #hybrid()} 共用同一个字面量。 */
    public static final String MODE_LEGACY = "legacy";

    /** {@code mode} 的"走混合检索（structured + lexical + semantic + fusion + rerank + gate）"取值。 */
    public static final String MODE_HYBRID = "hybrid";

    /**
     * {@code mode} 的合法取值（顺序即报错文案 {@code "允许 legacy|hybrid"}）。
     *
     * <p>与 {@link #FUSION_MODES} 等同一性质：定义在这里，{@code EvalTierService.ENUM_MODE} 是指向本对象的引用。
     * 这一份曾经是收口时唯一的漏网：往校验白名单里加 {@code "legacy_v2"}，
     * 校验过、落库成功，而运行侧的 {@link #hybrid()} 返回 {@code false} 按 legacy 跑，
     * {@code effectivePath} 也写 legacy——<b>配置说 legacy_v2、报告说 legacy，两边都不报错</b>。
     *
     * <p>{@link #hybrid()} 只回答"是不是 {@link #MODE_HYBRID}"，所以这里<b>不能</b>用
     * {@code contains} 写成通用判定：要加第三种 mode，必须同时改 {@link #hybrid()}，
     * 否则它就是下一个"校验放行、运行侧不认"。
     */
    public static final List<String> MODES = List.of(MODE_LEGACY, MODE_HYBRID);

    /** {@code fusionMode} 的"做融合"取值。单独成常量是为了让 {@link #fusionRrf()} 与
     *  {@link #FUSION_MODES} 共用同一个字面量，而不是各写一遍 {@code "rrf"}。 */
    private static final String FUSION_RRF = "rrf";

    /**
     * {@code fusionMode} 的合法取值。
     *
     * <p>与 {@link #KEY_ORDER} 同一性质：<b>定义在这里，校验方只做委托</b>。
     * {@code EvalTierService.ENUM_FUSION} 是 {@code = SearchParams.FUSION_MODES} 的引用，
     * 不是另存一份字面量。往白名单加值只改这一处——运行侧的 {@link #fusionRrf()}
     * 与校验侧的 {@code oneOf()} 都从这条链上取值，想漏也漏不成。
     *
     * <p><b>顺序有意义</b>：{@code oneOf()} 的报错文案是 {@code String.join("|", 列表)}，
     * 即"允许 off|rrf"。重排会让报错文案变化（有测试逐字断言）。<b>加值请追加在末尾。</b>
     */
    public static final List<String> FUSION_MODES = List.of("off", FUSION_RRF);

    /**
     * {@code gateMode} 的合法取值（off / shadow / on）。
     *
     * <p>顺序即报错文案 {@code "允许 off|shadow|on"}，与收口前的字面量逐字一致；
     * 若改成 {@code on|off|shadow}，报错文案就变了，而 {@code validateOverrides} 的报错
     * 是前端直接展示给人看的。<b>加值请追加在末尾。</b>
     *
     * @see #normalizedGateMode()
     */
    public static final List<String> GATE_MODES = List.of("off", "shadow", "on");

    /**
     * {@code hnswIterativeScan} 的合法取值（pgvector 0.8.0 的三种扫描模式）。
     *
     * <p>顺序即报错文案 {@code "允许 off|relaxed_order|strict_order"}。<b>加值请追加在末尾。</b>
     *
     * @see #normalizedHnswIterativeScan()
     */
    public static final List<String> ITERATIVE_SCAN_VALUES = List.of("off", "relaxed_order", "strict_order");

    /** 全量复制。字段名与 {@link SearchProperties} 逐一对齐，不做任何归一化。 */
    public static SearchParams of(SearchProperties p) {
        return new SearchParams(
                p.getMode(),
                p.isLexicalEnabled(),
                p.isSemanticEnabled(),
                p.isStructuredEnabled(),
                p.getFusionMode(),
                p.isRerankEnabled(),
                p.getGateMode(),
                p.getGateThreshold(),
                p.isGateRequireIntentUnmatchable(),
                p.getRrfK(),
                p.getTopK(),
                p.getLexicalTopK(),
                p.getSemanticTopK(),
                p.getStructuredTopK(),
                p.getRerankTopK(),
                p.getPartsPerChunkFactor(),
                p.getHnswEfSearch(),
                p.getHnswIterativeScan());
    }

    /**
     * 应用覆盖，返回新实例（{@code null}/空 Map 返回 {@code this}）。
     *
     * @throws IllegalArgumentException 未知键、类型不符、int 字段收到带小数的值、整数溢出
     */
    public SearchParams with(Map<String, Object> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return this;
        }
        String nMode = mode;
        boolean nLexical = lexicalEnabled;
        boolean nSemantic = semanticEnabled;
        boolean nStructured = structuredEnabled;
        String nFusion = fusionMode;
        boolean nRerank = rerankEnabled;
        String nGate = gateMode;
        double nGateThreshold = gateThreshold;
        boolean nGateIntent = gateRequireIntentUnmatchable;
        int nRrfK = rrfK;
        int nTopK = topK;
        int nLexicalTopK = lexicalTopK;
        int nSemanticTopK = semanticTopK;
        int nStructuredTopK = structuredTopK;
        int nRerankTopK = rerankTopK;
        int nParts = partsPerChunkFactor;
        int nEfSearch = hnswEfSearch;
        String nIterative = hnswIterativeScan;

        for (Map.Entry<String, Object> e : overrides.entrySet()) {
            String key = e.getKey();
            Object raw = e.getValue();
            if (key == null) {
                throw new IllegalArgumentException("overrides 含 null 键");
            }
            switch (key) {
                case "mode" -> nMode = asString(key, raw);
                case "lexicalEnabled" -> nLexical = asBool(key, raw);
                case "semanticEnabled" -> nSemantic = asBool(key, raw);
                case "structuredEnabled" -> nStructured = asBool(key, raw);
                case "fusionMode" -> nFusion = asString(key, raw);
                case "rerankEnabled" -> nRerank = asBool(key, raw);
                case "gateMode" -> nGate = asString(key, raw);
                case "gateThreshold" -> nGateThreshold = asDouble(key, raw);
                case "gateRequireIntentUnmatchable" -> nGateIntent = asBool(key, raw);
                case "rrfK" -> nRrfK = asInt(key, raw);
                case "topK" -> nTopK = asInt(key, raw);
                case "lexicalTopK" -> nLexicalTopK = asInt(key, raw);
                case "semanticTopK" -> nSemanticTopK = asInt(key, raw);
                case "structuredTopK" -> nStructuredTopK = asInt(key, raw);
                case "rerankTopK" -> nRerankTopK = asInt(key, raw);
                case "partsPerChunkFactor" -> nParts = asInt(key, raw);
                case "hnswEfSearch" -> nEfSearch = asInt(key, raw);
                case "hnswIterativeScan" -> nIterative = asString(key, raw);
                default -> throw new IllegalArgumentException(
                        "未知参数 `" + key + "`：不在 SearchParams 的 18 个键内"
                                + "（注意 camelCase 且大小写敏感；basUrl / queryPrefix / userDict 等属禁止请求级项）");
            }
        }
        return new SearchParams(nMode, nLexical, nSemantic, nStructured, nFusion, nRerank, nGate,
                nGateThreshold, nGateIntent, nRrfK, nTopK, nLexicalTopK, nSemanticTopK,
                nStructuredTopK, nRerankTopK, nParts, nEfSearch, nIterative);
    }

    /**
     * 与 {@code SearchProperties.hybrid()}（已删除）逐字等价，<b>语义以本方法为准</b>。
     * <p>这个方法必须存在：调用点原来写的是 {@code props.hybrid()} / {@code props.fusionRrf()}，
     * 若无同名方法，替换时会有人"顺手"写成 {@code "hybrid".equals(params.mode())} —— 少了
     * {@code trim()} 与 {@code null} 保护，环境变量写成 {@code " hybrid "} 时行为就变了。
     *
     * <p><b>{@code mode == null} 必须仍是 {@code false}，不是 NPE、也不是 true</b>：
     * {@code mode} 是 record 组件，{@link #of(SearchProperties)} 只做复制，不保证非空
     * （{@code SearchProperties.mode} 的默认值不等于"永远有值"，测试里也会显式 set 成 null）。
     * 这里写成 {@code mode != null && ...} 而不是 {@code MODE_HYBRID.equalsIgnoreCase(mode.trim())}，
     * 就是为了让 null 走"不是 hybrid"这条路——与 {@code SearchProperties.hybrid()} 对 null 的处理一致。
     */
    public boolean hybrid() {
        return mode != null && MODE_HYBRID.equalsIgnoreCase(mode.trim());
    }

    /** 与 {@code SearchProperties.fusionRrf()}（已删除）逐字等价（非法值与 {@code null} 都 → {@code false}，见类注释）。
     *  与 {@link #hybrid()} 用同一种写法（{@code x != null && 常量.equalsIgnoreCase(x.trim())}），
     *  两个选择器读起来是同一个形状，避免下一个人以为其中一个的 null 处理是特例。 */
    public boolean fusionRrf() {
        return fusionMode != null && FUSION_RRF.equalsIgnoreCase(fusionMode.trim());
    }

    /**
     * 与 {@code SearchProperties.normalizedGateMode()}（已删除）<b>逐字等价</b>
     * （off / shadow / on，其余一律 off），<b>语义以本方法为准</b>。
     *
     * <p><b>不要"简化"成 {@code "on".equals(gateMode)}</b>：那样 {@code " ON "}、{@code "Shadow"}、
     * {@code " shadow "} 都会被判成 off —— 而 {@code EvalTierService.validateOverrides} 的
     * {@code oneOf()} 是先 {@code trim().toLowerCase()} 再比对枚举的，即"校验说合法、运行时当 off"。
     * 校验与运行必须共用同一套归一化语义，否则档位里写 {@code " shadow "} 会静默变成"门禁关闭"，
     * 而 E5/E6 的对比结论就整批作废。
     *
     * <p>白名单取 {@link #GATE_MODES}（与校验侧同一个对象），非法值<b>兜底成 {@code "off"}</b>——
     * 与另外两个 {@code normalizedXxx()} 的兜底值不同，理由见类注释。
     */
    public String normalizedGateMode() {
        String g = gateMode == null ? "off" : gateMode.trim().toLowerCase(Locale.ROOT);
        return GATE_MODES.contains(g) ? g : "off";
    }

    /**
     * {@code hnsw.iterative_scan} 的<b>实际会被应用的值</b>；{@code null} = 不 SET，
     * 由 Pg 的会话默认生效。
     *
     * <p><b>为什么"归一化"这件事归属参数定义方，而不是消费端</b>：{@code eval_tier.overrides}
     * 是 DB 里的一列 JSONB，数据有两条路进来——API（会被
     * {@code EvalTierService.validateOverrides} 的 {@code trim+lower} 归一）和
     * {@code UPDATE eval_tier SET overrides = ...}（绕过校验，什么写法都进得来）。
     * 归一化若只装在 API 那条路上，直改 DB 写进的 {@code " Strict_Order "}、
     * {@code "STRICT_ORDER"} 在运行时会被静默忽略——门只装一条路，另一条照样漏。
     * 所以归一化的唯一实现放在这里，消费端只能调本方法，不得自行
     * {@code trim()} / {@code equalsIgnoreCase()} / 兜底。
     *
     * <p><b>为什么返回 {@code null} 而不是把非法值原样返回</b>：本方法的返回值同时供给
     * {@link #resolvedView()}，而 {@code resolved} 的唯一用途是告诉审计"实际生效什么"。
     * 若非法值原样透传，{@code resolved.hnswIterativeScan} 会写 {@code "bogus"}，
     * 而运行时根本不会发 {@code SET}——那正是我们刚在 {@code gateMode} 上修掉的谎，
     * 换个键再来一遍。返回 {@code null} 表示"没设置"，与运行时行为一致。
     *
     * <p><b>返回 {@code null} 有两种来源，调用方不需要区分</b>：配置本来就是 {@code null}，
     * 或者配置了非法值。两种情况下运行时都不发 {@code SET}，实际行为取决于数据库会话默认值。
     * <b>本系统不假定该默认值是什么</b>——pgvector 0.8.0 的 {@code hnsw.iterative_scan}
     * 出厂默认是 {@code off}，但那属于数据库配置，不在我们的声明范围内，
     * 更不能由这里"补一个 off"替 DBA 下决定。要判断"配的是什么"请读 {@link #asMap()} 的原文，
     * 要判断"我们发了什么"请读本方法的返回值；<b>两段合起来才完整</b>——
     * 只看 {@code resolved} 会以为"这一项没配"，只看 {@code params} 会以为"配了 bogus 就按 bogus 跑"。
     *
     * <p>白名单取 {@link #ITERATIVE_SCAN_VALUES}：合法取值的定义与运行时的归一化在同一个类里，
     * 校验侧（{@code EvalTierService.ENUM_ITERATIVE}）只是委托。本方法只回答"syntax 上能不能用"，
     * 不负责"要不要支持新扫描模式"的决策——那是改 {@link #ITERATIVE_SCAN_VALUES} 的事。
     */
    public String normalizedHnswIterativeScan() {
        if (hnswIterativeScan == null) {
            return null;
        }
        String v = hnswIterativeScan.trim().toLowerCase(Locale.ROOT);
        return ITERATIVE_SCAN_VALUES.contains(v) ? v : null;
    }

    /**
     * 展开成 18 键全量 Map（顺序即 {@link #KEY_ORDER}）。
     *
     * <p><b>用途</b>：执行器把"这一题配置的 18 键原文"落进 {@code eval_case_result}，
     * 让报告与审计能读出"到底按什么参数跑的"。参考 {@link #with(Map)} 的入参形态，两者构成往返。
     *
     * <p><b>值是原样，不是归一化后的值</b>：{@code gateMode} 是 {@code " SHADOW "} 就返回
     * {@code " SHADOW "}，不是 {@code "shadow"}。因为往返要求
     * {@code of(p).with(of(p).asMap()).equals(of(p))}，若这里返回 {@code normalizedGateMode()}，
     * 往返就把原始值洗掉了——"当时配的是什么"和"运行时按什么理解"是两个问题，
     * 后者由 {@link #normalizedGateMode()} 等派生方法回答。
     *
     * <p><b>所以本方法的结果不能叫 effectiveParams</b>：它装的是配置原文，
     * {@code "bogus"} 会原样返回，而实际生效值是 {@code "off"}。要"实际生效值"请看
     * {@link #resolvedView()}；两者必须分开落库，混成一个字段就是名字在说谎。
     */
    public Map<String, Object> asMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String key : KEY_ORDER) {
            m.put(key, valueOf(key));
        }
        return m;
    }

    /**
     * 归一化后的"实际生效"派生值：消费点真正按什么判定。
     *
     * <p>每个值都<b>调现成的派生方法</b>（{@code hybrid()} / {@code normalizedGateMode()} /
     * {@code fusionRrf()}），绝不在这里重写 {@code "hybrid".equals(...)} 之类的判断——
     * 这份数据的唯一意义是"告诉审计实际生效什么"，它自己漂移了比没有更糟。
     *
     * <p>与 {@code config_snapshot.trials[].effectivePath} 是<b>同一个来源</b>（都走
     * {@code params.hybrid()}），所以快照里的路径与这里的 {@code path} 天然一致；
     * 若哪天有人给这边另写一份 {@code "hybrid".equals(mode)}，两处就会开始各说各话。
     *
     * <p><b>只列这四个键，不是漏了 14 个</b>：其余 14 个键的原文即生效值（{@code topK} 写 60
     * 就是 60，{@code rrfK} 写 60 就是 60），列出来会让读者误以为它们也会被归一化，
     * 反而制造"哪些键有陷阱"的假信号。<b>只有"原文 ≠ 生效值"的键才出现在这里</b>：
     * <ul>
     *   <li>{@code path} ← {@link #hybrid()}：{@code " HYBRID "} 原文，实际走 hybrid；</li>
     *   <li>{@code gateMode} ← {@link #normalizedGateMode()}：{@code "bogus"} 原文，实际按 off；</li>
     *   <li>{@code fusionModeIsRrf} ← {@link #fusionRrf()}：{@code "RRF"} 原文，实际按 rrf；</li>
     *   <li>{@code hnswIterativeScan} ← {@link #normalizedHnswIterativeScan()}：
     *       {@code "bogus"} 原文，实际不 SET（会话默认）。</li>
     * </ul>
     * 新增第五个此类键时，必须先在 {@link #KEY_ORDER} 之外补一个 {@code normalizedXxx()}
     * （见类注释的规矩），再往这里加一行——顺序反了就会出现"resolved 里有、消费端各写一份"。
     */
    public Map<String, Object> resolvedView() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("path", hybrid() ? "hybrid" : "legacy");
        r.put("gateMode", normalizedGateMode());
        r.put("fusionModeIsRrf", fusionRrf());
        r.put("hnswIterativeScan", normalizedHnswIterativeScan());
        return r;
    }

    /**
     * 按 {@link #KEY_ORDER} 的键名取值。
     * <p>键名对不上时<b>抛异常而不是跳过</b>：那说明 {@code KEY_ORDER} 里加了键但
     * {@code SearchParams} 没加对应 component（或反过来），静默跳过会让落库参数少一个键，
     * 而少一个键的报告在审计时会被读成"这一项没配"。
     */
    private Object valueOf(String key) {
        return switch (key) {
            case "mode" -> mode;
            case "lexicalEnabled" -> lexicalEnabled;
            case "semanticEnabled" -> semanticEnabled;
            case "structuredEnabled" -> structuredEnabled;
            case "fusionMode" -> fusionMode;
            case "rerankEnabled" -> rerankEnabled;
            case "gateMode" -> gateMode;
            case "gateThreshold" -> gateThreshold;
            case "gateRequireIntentUnmatchable" -> gateRequireIntentUnmatchable;
            case "rrfK" -> rrfK;
            case "topK" -> topK;
            case "lexicalTopK" -> lexicalTopK;
            case "semanticTopK" -> semanticTopK;
            case "structuredTopK" -> structuredTopK;
            case "rerankTopK" -> rerankTopK;
            case "partsPerChunkFactor" -> partsPerChunkFactor;
            case "hnswEfSearch" -> hnswEfSearch;
            case "hnswIterativeScan" -> hnswIterativeScan;
            default -> throw new IllegalStateException(
                    "SearchParams.asMap() 不认识键 `" + key + "`：KEY_ORDER 与 "
                            + "SearchParams 的组件已不同步，补上对应 component 与 switch 分支再发布");
        };
    }

    // ============================== 类型转换 ==============================

    private static String asString(String key, Object raw) {
        if (raw instanceof CharSequence cs) {
            return cs.toString();
        }
        throw new IllegalArgumentException("`" + key + "` 必须是字符串，收到 " + describe(raw));
    }

    /** 接受 Boolean，以及 "true"/"false" 字符串（与 EvalTierService.validateOverrides 一致，避免同一个 Map 一处过一处不过）。 */
    private static boolean asBool(String key, Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof CharSequence cs) {
            String t = cs.toString().trim();
            if ("true".equalsIgnoreCase(t)) {
                return true;
            }
            if ("false".equalsIgnoreCase(t)) {
                return false;
            }
        }
        throw new IllegalArgumentException("`" + key + "` 必须是布尔（true/false），收到 " + describe(raw));
    }

    /**
     * int 字段：<b>带小数的值一律拒绝，不截断</b>。
     * <p>{@code rrfK=3.5} 传进来，截断成 3 会让"实验参数"与"实际生效值"静默不一致；
     * 该由调用方决定是 round 还是拒绝，不是这里替它决定。
     */
    private static int asInt(String key, Object raw) {
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d)) {
                throw new IllegalArgumentException(
                        "`" + key + "` 必须是整数，收到 " + describe(raw) + "（不做截断，请调用方自行取整）");
            }
            if (d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("`" + key + "` 超出 int 范围：" + raw);
            }
            return (int) d;
        }
        if (raw instanceof CharSequence cs) {
            String t = cs.toString().trim();
            // 10 位是为了容纳 "-2147483648"（Integer.MIN_VALUE 本身是 10 个字符）；
            // 但 "2147483648" 也能匹配正则，parseInt 会抛 NumberFormatException。
            // 契约上这里只抛 IllegalArgumentException，所以必须兜住，别让越界值以另一种异常类型逃出去。
            if (t.matches("[+-]?\\d{1,10}")) {
                try {
                    return Integer.parseInt(t);
                } catch (NumberFormatException ignore) {
                    throw new IllegalArgumentException("`" + key + "` 超出 int 范围：\"" + t + "\"");
                }
            }
            throw new IllegalArgumentException("`" + key + "` 必须是整数，收到 \"" + t + "\"");
        }
        throw new IllegalArgumentException("`" + key + "` 必须是整数，收到 " + describe(raw));
    }

    /** gateThreshold：整数与小数都接受（JSON 里 0 与 0.05 都可能出现）。 */
    private static double asDouble(String key, Object raw) {
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw instanceof CharSequence cs) {
            try {
                return Double.parseDouble(cs.toString().trim());
            } catch (NumberFormatException ignore) {
                // 落到下面统一报错
            }
        }
        throw new IllegalArgumentException("`" + key + "` 必须是数字，收到 " + describe(raw));
    }

    private static String describe(Object raw) {
        if (raw == null) {
            return "null";
        }
        String s = String.valueOf(raw);
        return raw instanceof CharSequence
                ? "\"" + s + "\""
                : s + "（" + raw.getClass().getSimpleName() + "）";
    }
}
