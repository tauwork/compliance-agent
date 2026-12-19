package com.pcmvp.rule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleVersion;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleVersionMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.RuleHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 规则评估服务：对规则DSL（JSON条件数组，全部AND）做进程内确定性解释执行。
 *
 * 实现说明（M1架构决策）：
 *  - 原方案为 DSL→DRL→Drools（RETE）。开发环境JDK 23下 Drools 7.74 对 Map 事实
 *    内联谓词编译存在确定性缺陷（RuleBuildContext.getDialect() NPE，java/mvel方言均复现），
 *    故M1改为内置DSL解释器直接执行同一份JSON DSL。
 *  - 判定语义完全等价且严格确定：同一数据+同一规则必得同一结论（K2原则），无LLM参与；
 *  - DSL算子：eq/neq/gt/gte/lt/lte/in/lt_field（字段间比较）；
 *    submitted/stated（材料核对原语，field固定为declaration_material，事实在派生键
 *    material:<材料名> / material_content:<材料名>:<内容> 上，见 MaterialRowWriter）；
 *    条件为空视为不命中；
 *  - null字段不命中任何比较条件（guard语义，与原Drools生成逻辑一致）；材料核对原语例外：
 *    行缺失/未确认为 true 即命中（fail-closed，见方案"申报未附该材料即命中"）；
 *  - 后续如需RETE性能优化，可在JDK 21运行时环境下恢复Drools内核，DSL无需变更。
 */
@Service
public class DroolsEvalService {

    private static final Logger log = LoggerFactory.getLogger(DroolsEvalService.class);

    private final RuleMapper ruleMapper;
    private final RuleVersionMapper versionMapper;
    private final ObjectMapper om = new ObjectMapper();

    public DroolsEvalService(RuleMapper ruleMapper, RuleVersionMapper versionMapper) {
        this.ruleMapper = ruleMapper;
        this.versionMapper = versionMapper;
    }

    /** 兼容既有热更新语义：规则库变更后无需失效缓存（每次评估实时读库+解释执行） */
    public void invalidate() {
        // no-op：内置解释器无编译缓存
    }

    /**
     * 该规则是否为材料判定规则：dsl 任一条件 field=declaration_material。
     * 结构性判定（不识别政策号/条款号/规则 id）。材料核对事实只存在于申报单域
     * （declaration_material 行，经 MaterialRowWriter 派生），缺少该上下文的判定入口
     * （如文档影子审查）应据此跳过此类规则，避免 fail-closed 全量误报。
     */
    public boolean isMaterialRule(Rule rule) {
        if (rule == null || rule.getDsl() == null || rule.getDsl().isBlank()) {
            return false;
        }
        try {
            List<Map<String, Object>> conds = om.readValue(rule.getDsl(),
                    new TypeReference<List<Map<String, Object>>>() {});
            return conds.stream().anyMatch(c -> "declaration_material".equals(String.valueOf(c.get("field"))));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 材料门控结果：guardedMaterials 为存在 submitted 规则的材料名（材料未提交时只亮材料缺失规则，
     * 同材料 stated 子规则不亮）；suppressedRuleCodes 为「只有 stated 规则的缺失材料」中除代表规则外的
     * 其余 stated 规则，避免一份材料未提交时多条内容子规则逐条命中。纯结构识别，不识别政策号/材料名。
     */
    public record MaterialGate(Set<String> guardedMaterials, Set<String> suppressedRuleCodes) {
        public static final MaterialGate EMPTY = new MaterialGate(Set.of(), Set.of());

        public MaterialGate {
            guardedMaterials = guardedMaterials == null ? Set.of() : Set.copyOf(guardedMaterials);
            suppressedRuleCodes = suppressedRuleCodes == null ? Set.of() : Set.copyOf(suppressedRuleCodes);
        }

        public boolean suppresses(Rule rule) {
            return rule != null && rule.getCode() != null && suppressedRuleCodes.contains(rule.getCode());
        }
    }

    /**
     * 按材料分组构造门控：
     * <ul>
     *   <li>有 submitted 规则的材料：沿用原门控，未提交时只亮 submitted 规则；</li>
     *   <li>只有 stated 规则的材料且材料未找到（material:&lt;名&gt; 不为 true）：保留 code 最小的一条作为代表正常判定，
     *       其余同材料 stated 规则抑制，避免逐条亮红且不静默放过。</li>
     * </ul>
     * 一切识别只依据 DSL 中的 declaration_material 条件与规则 code，不识别政策号、条款号或材料名清单。
     */
    public MaterialGate materialGate(Collection<Rule> rules, Map<String, Object> fact) {
        if (rules == null || rules.isEmpty()) {
            return MaterialGate.EMPTY;
        }
        Map<Long, List<RuleVersion>> versions = loadVersions(new ArrayList<>(rules));
        Set<String> submitted = new LinkedHashSet<>();
        Map<String, List<Rule>> statedByMaterial = new LinkedHashMap<>();
        for (Rule r : rules) {
            if (r == null || r.getDsl() == null || r.getDsl().isBlank()) {
                continue;
            }
            List<Map<String, Object>> conds;
            try {
                String dsl = RuleVersionSelector.effectiveDsl(r.getDsl(),
                        versions.getOrDefault(r.getId(), List.of()), LocalDateTime.now());
                conds = om.readValue(dsl, new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception e) {
                log.warn("material gate parse failed code={}", r.getCode(), e);
                continue;
            }
            for (Map<String, Object> c : conds) {
                if (!"declaration_material".equals(String.valueOf(c.get("field")))) {
                    continue;
                }
                String name = c.get("value") == null ? "" : String.valueOf(c.get("value")).trim();
                if (name.isBlank()) {
                    continue;
                }
                String op = String.valueOf(c.get("op"));
                if ("submitted".equals(op)) {
                    submitted.add(name);
                } else if ("stated".equals(op)) {
                    statedByMaterial.computeIfAbsent(name, k -> new ArrayList<>()).add(r);
                }
            }
        }
        Set<String> suppressed = new LinkedHashSet<>();
        for (Map.Entry<String, List<Rule>> entry : statedByMaterial.entrySet()) {
            String name = entry.getKey();
            if (submitted.contains(name)) {
                continue;
            }
            if (fact != null && Boolean.TRUE.equals(fact.get("material:" + name))) {
                continue;
            }
            List<Rule> group = entry.getValue().stream()
                    .distinct()
                    .sorted(Comparator.comparing((Rule r) -> r.getCode() == null ? "" : r.getCode())
                            .thenComparingLong(r -> r.getId() == null ? Long.MAX_VALUE : r.getId()))
                    .toList();
            for (int i = 1; i < group.size(); i++) {
                String code = group.get(i).getCode();
                if (code != null && !code.isBlank()) {
                    suppressed.add(code);
                }
            }
        }
        return new MaterialGate(submitted, suppressed);
    }

    /**
     * 从适用规则集合中提取“有材料要求”的材料名：DSL 中存在 declaration_material + submitted 条件。
     * 用于建立门控：这些材料未提交/缺少材料事实时，只亮材料缺失规则，同材料的 stated 内容子规则不再命中。
     * 纯结构识别，不识别政策号、条款号，也不内置材料名清单。
     */
    public Set<String> submittedMaterials(Collection<Rule> rules) {
        return materialGate(rules, Map.of()).guardedMaterials();
    }

    /** 对一批事实执行全部已发布规则（全场景，遗留兼容） */
    public List<RuleHit> eval(List<Map<String, Object>> facts) {
        return eval(facts, null);
    }

    /** 对一批事实执行指定场景的已发布规则（场景隔离） */
    public List<RuleHit> eval(List<Map<String, Object>> facts, String scenario) {
        return evalRules(facts, selectRules(scenario, null));
    }

    /**
     * 已发布且启用的规则。setIds 非空时再限在这些规则集内，并仍按业务类型隔离。
     */
    public List<Rule> selectRules(String scenario, Collection<Long> setIds) {
        return selectRules(scenario, setIds, null);
    }

    /**
     * 已发布且启用的规则，租赁场景再按条线隔离。
     * <p>租赁场景缺条线时一条都不放行：宁可 UNCONFIGURED，也不让政府规则跑进集体预审。
     */
    public List<Rule> selectRules(String scenario, Collection<Long> setIds, String leaseSegment) {
        LambdaQueryWrapper<Rule> query = new LambdaQueryWrapper<Rule>()
                .eq(Rule::getStatus, "published")
                .eq(Rule::getEnabled, true)
                .and(w -> w.eq(Rule::getEffective, true).or().isNull(Rule::getEffective))
                .isNull(Rule::getMergedInto);
        if (scenario != null && !scenario.isBlank()) {
            query.eq(Rule::getScenario, scenario);
        }
        if (setIds != null && !setIds.isEmpty()) {
            query.in(Rule::getSetId, setIds);
        }
        if (LeaseSegment.isLease(scenario)) {
            if (leaseSegment == null || leaseSegment.isBlank()) {
                return List.of();
            }
            query.eq(Rule::getLeaseSegment, leaseSegment);
        }
        return ruleMapper.selectList(query);
    }

    public List<RuleHit> evalRules(List<Map<String, Object>> facts, List<Rule> rules) {
        return evalRules(facts, rules, Set.of());
    }

    /** 带材料门控的批量判定：被抑制的同材料 stated 子规则不参与命中。 */
    public List<RuleHit> evalRules(List<Map<String, Object>> facts, List<Rule> rules, MaterialGate gate) {
        if (gate == null) {
            return evalRules(facts, rules, Set.of());
        }
        List<Rule> kept = rules == null ? List.of()
                : rules.stream().filter(r -> !gate.suppresses(r)).toList();
        return evalRules(facts, kept, gate.guardedMaterials());
    }

    public List<RuleHit> evalRules(List<Map<String, Object>> facts, List<Rule> rules,
                                   Set<String> guardedMaterials) {
        long start = System.currentTimeMillis();
        List<RuleHit> hits = new ArrayList<>();
        if (facts == null || facts.isEmpty() || rules == null || rules.isEmpty()) {
            return hits;
        }
        String scenario = rules.get(0).getScenario();
        Map<Long, List<RuleVersion>> versions = loadVersions(rules);
        for (Rule r : rules) {
            List<Map<String, Object>> conds;
            try {
                String dsl = RuleVersionSelector.effectiveDsl(
                        r.getDsl(), versions.getOrDefault(r.getId(), List.of()), LocalDateTime.now());
                conds = om.readValue(dsl, new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception e) {
                log.error("rule dsl parse failed code={} scenario={}", r.getCode(), scenario, e);
                throw new IllegalStateException("规则 " + r.getCode() + " DSL解析失败: " + e.getMessage());
            }
            for (int i = 0; i < facts.size(); i++) {
                if (match(conds, facts.get(i), guardedMaterials)) {
                    hits.add(new RuleHit(r.getCode(), r.getName(),
                            HitSeverity.fromReviewRequired(r.getReviewRequired()), i));
                }
            }
        }
        log.debug("rule eval completed scenario={} facts={} rules={} hits={} cost={}ms",
                scenario, facts.size(), rules.size(), hits.size(), System.currentTimeMillis() - start);
        return hits;
    }

    /**
     * 逐条件对照（decisionView 命中明细用）：DSL 解析与 evalRules 同源（含生效版本选择），
     * pass 复用 matchOne 同一比较语义，展示结论与命中结论不可能漂移。
     * 输出结构化行 {field, op, value, actual, pass}；lt_field 另带 actualOther（另一字段当时取值）；
     * submitted/stated 的 actual 取派生键 material:<名> / material_content:<名>:<内容> 的核对结果。
     * 文案翻译由展示层（audit-module RuleHitEvidence）负责，本方法不做任何中文映射。
     */
    public List<Map<String, Object>> explain(Rule rule, Map<String, Object> fact) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (rule == null || rule.getDsl() == null || rule.getDsl().isBlank() || fact == null) {
            return out;
        }
        List<Map<String, Object>> conds;
        try {
            String dsl = RuleVersionSelector.effectiveDsl(rule.getDsl(),
                    loadVersions(List.of(rule)).getOrDefault(rule.getId(), List.of()), LocalDateTime.now());
            conds = om.readValue(dsl, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            log.warn("rule explain dsl parse failed code={}", rule.getCode(), e);
            return out;
        }
        for (Map<String, Object> c : conds) {
            String field = String.valueOf(c.get("field"));
            String op = String.valueOf(c.get("op"));
            Object value = c.get("value");
            boolean pass;
            Object actual;
            if ("submitted".equals(op) || "stated".equals(op)) {
                String name = value == null ? "" : String.valueOf(value).trim();
                if ("submitted".equals(op)) {
                    actual = fact.get("material:" + name);
                } else {
                    String content = c.get("content") == null ? "" : String.valueOf(c.get("content")).trim();
                    actual = fact.get("material_content:" + name + ":" + content);
                }
                pass = matchMaterial(c, fact, op, value, Set.of());
            } else {
                actual = fact.get(field);
                pass = matchOne(c, fact, Set.of());
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("field", field);
            row.put("op", op);
            row.put("value", value);
            if ("stated".equals(op)) {
                row.put("content", c.get("content") == null ? "" : String.valueOf(c.get("content")).trim());
            }
            row.put("actual", actual);
            if ("lt_field".equals(op) && value != null) {
                row.put("actualOther", fact.get(String.valueOf(value)));
            }
            row.put("pass", pass);
            out.add(row);
        }
        return out;
    }

    private Map<Long, List<RuleVersion>> loadVersions(List<Rule> rules) {
        List<Long> ids = rules.stream().map(Rule::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty() || versionMapper == null) {
            return Map.of();
        }
        try {
            List<RuleVersion> rows = versionMapper.selectList(new LambdaQueryWrapper<RuleVersion>()
                    .in(RuleVersion::getRuleId, ids)
                    .eq(RuleVersion::getStatus, "active"));
            return rows.stream().collect(Collectors.groupingBy(RuleVersion::getRuleId));
        } catch (Exception e) {
            log.warn("rule_version unavailable, fallback to rule.dsl", e);
            return Map.of();
        }
    }

    /** 三值判定结果：条件全成立 / 存在确定不成立 / 无确定失败但有无法判断的条件。 */
    public enum Outcome { MATCH, NO_MATCH, UNDETERMINED }

    /**
     * 基于条件的三值判定：与 explain / evalRules 使用同一份生效版本 DSL。
     * 条件之间是 AND；任一条件确定 FALSE → NO_MATCH；否则任一 UNKNOWN → UNDETERMINED；
     * 全部 TRUE → MATCH。字段缺失/null/空白、lt_field 任一侧缺失或非数值均视为 UNKNOWN；
     * submitted/stated 材料条件沿用布尔语义，不改为三值。
     */
    public Outcome outcome(Rule rule, Map<String, Object> fact) {
        return outcome(rule, fact, Set.of());
    }

    /** 带材料门控的三值判定：被抑制的同材料 stated 子规则按 NO_MATCH 处理。 */
    public Outcome outcome(Rule rule, Map<String, Object> fact, MaterialGate gate) {
        if (gate != null && gate.suppresses(rule)) {
            return Outcome.NO_MATCH;
        }
        return outcome(rule, fact, gate == null ? Set.of() : gate.guardedMaterials());
    }

    public Outcome outcome(Rule rule, Map<String, Object> fact, Set<String> guardedMaterials) {
        if (rule == null || rule.getDsl() == null || rule.getDsl().isBlank()) {
            return Outcome.NO_MATCH;
        }
        List<Map<String, Object>> conds;
        try {
            List<RuleVersion> versions = rule.getId() == null ? List.of()
                    : loadVersions(List.of(rule)).getOrDefault(rule.getId(), List.of());
            String dsl = RuleVersionSelector.effectiveDsl(rule.getDsl(), versions, LocalDateTime.now());
            conds = om.readValue(dsl, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            log.warn("rule outcome dsl parse failed code={}", rule.getCode(), e);
            return Outcome.UNDETERMINED;
        }
        return outcome(conds, fact, guardedMaterials);
    }

    Outcome outcome(List<Map<String, Object>> conds, Map<String, Object> fact) {
        return outcome(conds, fact, Set.of());
    }

    Outcome outcome(List<Map<String, Object>> conds, Map<String, Object> fact,
                    Set<String> guardedMaterials) {
        if (conds == null || conds.isEmpty()) {
            return Outcome.NO_MATCH;
        }
        boolean unknown = false;
        for (Map<String, Object> c : conds) {
            Boolean truth = conditionTruth(c, fact, guardedMaterials);
            if (Boolean.FALSE.equals(truth)) {
                return Outcome.NO_MATCH;
            }
            if (truth == null) {
                unknown = true;
            }
        }
        return unknown ? Outcome.UNDETERMINED : Outcome.MATCH;
    }

    private static Boolean conditionTruth(Map<String, Object> c, Map<String, Object> fact,
                                          Set<String> guardedMaterials) {
        String op = String.valueOf(c.get("op"));
        if ("submitted".equals(op) || "stated".equals(op)) {
            return matchMaterial(c, fact, op, c.get("value"), guardedMaterials);
        }
        if ("lt_field".equals(op)) {
            if (fact == null) return null;
            Object v = fact.get(String.valueOf(c.get("field")));
            Object other = fact.get(String.valueOf(c.get("value")));
            if (missing(v) || missing(other)) return null;
            if (!(v instanceof Number a) || !(other instanceof Number b)) return null;
            return Double.compare(a.doubleValue(), b.doubleValue()) < 0;
        }
        return ternary(c, fact);
    }

    /** 全部条件AND；任一字段为null则该条件不命中 */
    boolean match(List<Map<String, Object>> conds, Map<String, Object> fact) {
        return match(conds, fact, Set.of());
    }

    boolean match(List<Map<String, Object>> conds, Map<String, Object> fact,
                  Set<String> guardedMaterials) {
        for (Map<String, Object> c : conds) {
            if (!matchOne(c, fact, guardedMaterials)) {
                return false;
            }
        }
        return !conds.isEmpty();
    }

    /** 规则条件要用、事实里却没有的字段。空串算有值。 */
    public List<String> missingFields(Rule rule, Map<String, Object> fact) {
        Set<String> missing = new LinkedHashSet<>();
        if (rule == null || rule.getDsl() == null) {
            return List.of();
        }
        List<Map<String, Object>> conds;
        try {
            conds = om.readValue(rule.getDsl(), new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return List.of();
        }
        for (Map<String, Object> c : conds) {
            String op = String.valueOf(c.get("op"));
            if ("submitted".equals(op) || "stated".equals(op)) {
                String name = c.get("value") == null ? "" : String.valueOf(c.get("value")).trim();
                String key = "submitted".equals(op)
                        ? "material:" + name
                        : "material_content:" + name + ":" + String.valueOf(c.get("content")).trim();
                if (absent(fact, key)) {
                    missing.add(key);
                }
                continue;
            }
            String field = String.valueOf(c.get("field"));
            if (absent(fact, field)) {
                missing.add(field);
            }
            if ("lt_field".equals(op) && absent(fact, String.valueOf(c.get("value")))) {
                missing.add(String.valueOf(c.get("value")));
            }
        }
        return List.copyOf(missing);
    }

    private static boolean absent(Map<String, Object> fact, String field) {
        return fact == null || !fact.containsKey(field) || fact.get(field) == null;
    }

    private boolean matchOne(Map<String, Object> c, Map<String, Object> fact,
                             Set<String> guardedMaterials) {
        String field = String.valueOf(c.get("field"));
        String op = String.valueOf(c.get("op"));
        Object value = c.get("value");
        if ("submitted".equals(op) || "stated".equals(op)) {
            return matchMaterial(c, fact, op, value, guardedMaterials);
        }
        Object v = fact.get(field);
        if (v == null) {
            return false;
        }
        return switch (op) {
            case "eq" -> eq(v, value);
            case "neq" -> !eq(v, value);
            case "gt" -> cmp(v, value) > 0;
            case "gte" -> cmp(v, value) >= 0;
            case "lt" -> cmp(v, value) < 0;
            case "lte" -> cmp(v, value) <= 0;
            case "lt_field" -> {
                Object other = fact.get(String.valueOf(value));
                yield other != null && cmp(v, other) < 0;
            }
            case "in" -> {
                if (!(value instanceof List<?> vals)) yield true;
                yield vals.stream().anyMatch(x -> eq(v, x));
            }
            case "not_in" -> {
                if (!(value instanceof List<?> vals)) yield true;
                yield vals.stream().noneMatch(x -> eq(v, x));
            }
            default -> throw new IllegalArgumentException("不支持的算子: " + op);
        };
    }

    /**
     * 材料核对原语：submitted=申报未附该材料（行缺失或未确认为已提交）即命中；
     * stated=材料未写明 content（含整行缺失）即命中。规则数据残缺（value/content 为空）不判定。
     * 门控：当材料名属于 guardedMaterials（本次适用规则集中存在该材料的 submitted 要求规则）
     * 且材料事实不为已提交时，stated 不再命中——由材料缺失规则单独亮灯，避免子项全部跟着亮；
     * 仅有 stated 规则、没有 submitted 要求的材料不受影响。
     */
    private static boolean matchMaterial(Map<String, Object> c, Map<String, Object> fact,
                                         String op, Object value, Set<String> guardedMaterials) {
        String name = value == null ? "" : String.valueOf(value).trim();
        if (name.isBlank()) {
            return false;
        }
        if ("submitted".equals(op)) {
            return !Boolean.TRUE.equals(fact.get("material:" + name));
        }
        String content = c.get("content") == null ? "" : String.valueOf(c.get("content")).trim();
        if (content.isBlank()) {
            return false;
        }
        if (guardedMaterials != null && guardedMaterials.contains(name)
                && !Boolean.TRUE.equals(fact.get("material:" + name))) {
            return false;
        }
        return !Boolean.TRUE.equals(fact.get("material_content:" + name + ":" + content));
    }

    /**
     * 三态条件求值（例外谓词分支求值用）：TRUE / FALSE，返回 null 表示 UNKNOWN。
     * 与 matchOne 共享同一比较语义，区别是事实缺失/null/空串时返回 UNKNOWN 而非命中失败。
     */
    public static Boolean ternary(Map<String, Object> c, Map<String, Object> fact) {
        if (c == null || fact == null) return null;
        String field = String.valueOf(c.get("field"));
        String op = String.valueOf(c.get("op"));
        Object v = fact.get(field);
        if (missing(v)) return null;
        Object value = c.get("value");
        try {
            return switch (op) {
                case "eq" -> eq(v, value);
                case "neq" -> !eq(v, value);
                case "gt" -> cmp(v, value) > 0;
                case "gte" -> cmp(v, value) >= 0;
                case "lt" -> cmp(v, value) < 0;
                case "lte" -> cmp(v, value) <= 0;
                case "lt_field" -> {
                    Object other = fact.get(String.valueOf(value));
                    if (missing(other)) yield null;
                    yield cmp(v, other) < 0;
                }
                case "in" -> {
                    if (!(value instanceof List<?> vals)) yield true;
                    yield vals.stream().anyMatch(x -> eq(v, x));
                }
                case "not_in" -> {
                    if (!(value instanceof List<?> vals)) yield true;
                    yield vals.stream().noneMatch(x -> eq(v, x));
                }
                default -> null;
            };
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean missing(Object value) {
        return value == null || (value instanceof String s && s.isBlank());
    }

    /** 相等比较：数值统一转double比较，其余equals */
    private static boolean eq(Object v, Object value) {
        if (v instanceof Number a && value instanceof Number b) {
            return a.doubleValue() == b.doubleValue();
        }
        if (value == null) return false;
        return v.equals(value);
    }

    /** 数值比较（BigDecimal/Integer/Double统一转double） */
    @SuppressWarnings("unchecked")
    private static int cmp(Object v, Object value) {
        if (v instanceof Number a && value instanceof Number b) {
            return Double.compare(a.doubleValue(), b.doubleValue());
        }
        if (value != null && v instanceof Comparable a && value instanceof Comparable b
                && v.getClass() == value.getClass()) {
            return a.compareTo(b);
        }
        throw new IllegalArgumentException("不可比较的类型: " + v + " vs " + value);
    }
}
