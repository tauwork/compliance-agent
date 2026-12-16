package com.pcmvp.audit.review;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DecisionViewCatalog;
import com.pcmvp.rule.service.DroolsEvalService;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * decisionView 装配器（只读）：评审一笔单据时按目录的 18 个判定点依次看到「要过的关」，
 * 每关下并排展示在场政策的规则及命中/缺字段情况。不回写 opinion/hits，判定引擎与 DSL 不动。
 */
@Service
public class DecisionViewAssembler {

    private final RuleMapper ruleMapper;
    private final RuleSourceMapper sourceMapper;
    private final PolicyMapper policyMapper;
    private final DroolsEvalService eval;
    private final DecisionViewCatalog catalog;
    private final RuleHitEvidence evidence;
    private final ObjectMapper om = new ObjectMapper();

    public DecisionViewAssembler(RuleMapper ruleMapper, RuleSourceMapper sourceMapper,
                                 PolicyMapper policyMapper, DroolsEvalService eval, DecisionViewCatalog catalog,
                                 RuleHitEvidence evidence) {
        this.ruleMapper = ruleMapper;
        this.sourceMapper = sourceMapper;
        this.policyMapper = policyMapper;
        this.eval = eval;
        this.catalog = catalog;
        this.evidence = evidence;
    }

    /** 启动校验：已发布且启用的目录场景规则必须已归点，否则启动失败并列出 code。 */
    @PostConstruct
    public void requireDecisionPointOnPublishedRules() {
        List<Rule> unassigned = ruleMapper.selectList(new LambdaQueryWrapper<Rule>()
                .eq(Rule::getStatus, "published")
                .eq(Rule::getEnabled, true)
                .eq(Rule::getScenario, catalog.scenario())
                .isNull(Rule::getDecisionPoint));
        if (!unassigned.isEmpty()) {
            throw new IllegalStateException("已发布" + catalog.scenario() + "规则存在未归点，启动失败："
                    + unassigned.stream().map(Rule::getCode).sorted().collect(Collectors.joining("、")));
        }
    }

    /**
     * @param leaseSegment 租赁条线：只装配同条线规则，未命中但仍展示的规则也必须同条线
     */
    public Map<String, Object> assemble(Map<String, Object> fact, AuditVerdict v, List<RuleHit> hits,
                                        String leaseSegment) {
        List<Long> policyIds = v == null || v.policyIds() == null ? List.of() : v.policyIds();
        var scoped = inScopeRules(policyIds, leaseSegment);
        Map<String, Object> out = build(fact, v, hits, scoped.rules(), scoped.policyOf(), scoped.hintOf());
        out.put("leaseSegment", leaseSegment);
        return out;
    }

    /** 在场规则：已发布且启用的目录场景规则，经 rule_source 过滤出 policyId ∈ 在场政策。
     *  在场政策由 LeaseRuleScope 给出（公共政策全量在场 + 字号命中的企业制度）；
     *  无当事人时引擎跑全部公共政策规则（legacy 路径，policyIds 只含公共政策），视图不过滤，保持与命中一致。 */
    Scoped inScopeRules(List<Long> policyIds, String leaseSegment) {
        List<Rule> all = eval.selectRules(catalog.scenario(), null, leaseSegment);
        if (all.isEmpty()) {
            return new Scoped(List.of(), Map.of(), Map.of());
        }
        List<Long> ids = all.stream().map(Rule::getId).toList();
        Map<Long, Long> policyOf = new HashMap<>();
        Map<Long, String> hintOf = new HashMap<>();
        for (RuleSource s : sourceMapper.selectList(new LambdaQueryWrapper<RuleSource>()
                .in(RuleSource::getRuleId, ids))) {
            if (s.getPolicyId() != null && !policyOf.containsKey(s.getRuleId())) {
                policyOf.put(s.getRuleId(), s.getPolicyId());
            }
            if (s.getCheckHint() != null && !s.getCheckHint().isBlank()) {
                hintOf.putIfAbsent(s.getRuleId(), s.getCheckHint());
            }
        }
        List<Rule> rules = all.stream()
                .filter(r -> policyIds.isEmpty() || policyOf.containsKey(r.getId()))
                .sorted(Comparator.comparing(Rule::getCode, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        return new Scoped(rules, policyOf, hintOf);
    }

    record Scoped(List<Rule> rules, Map<Long, Long> policyOf, Map<Long, String> hintOf) {}

    Map<String, Object> build(Map<String, Object> fact, AuditVerdict v, List<RuleHit> hits,
                              List<Rule> rules, Map<Long, Long> policyOf, Map<Long, String> hintOf) {
        String path = derivePath(fact, rules);
        Set<String> hitCodes = hits == null ? Set.of()
                : hits.stream().map(RuleHit::getCode).collect(Collectors.toSet());
        List<Map<String, Object>> points = new ArrayList<>();
        List<Map<String, Object>> advisories = new ArrayList<>();
        for (DecisionViewCatalog.NamedCode point : catalog.points()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", point.getCode());
            row.put("name", point.getName());
            String reason = applicabilityReason(point.getCode(), path, rules, fact);
            if (reason != null) {
                row.put("status", "NOT_APPLICABLE");
                row.put("reason", reason);
                row.put("rules", List.of());
                points.add(row);
                continue;
            }
            List<Rule> under = rules.stream()
                    .filter(r -> point.getCode().equals(r.getDecisionPoint()))
                    .toList();
            if (under.isEmpty()) {
                row.put("status", "NO_RULE");
                row.put("rules", List.of());
                points.add(row);
                continue;
            }
            List<Map<String, Object>> ruleRows = new ArrayList<>();
            boolean anyHit = false;
            boolean anyAdvisory = false;
            for (Rule r : under) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("code", r.getCode());
                item.put("policyId", policyOf.get(r.getId()));
                item.put("name", r.getName());
                item.put("clauseRef", r.getClauseRef());
                item.put("severity", r.getSeverity());
                boolean hit = hitCodes.contains(r.getCode());
                // 表单路径引擎没算缺字段，装配器补算；已执行未命中 missing 为空
                List<String> missing = hit ? List.of() : eval.missingFields(r, fact);
                boolean advisory = !hit && eval.outcome(r, fact) == DroolsEvalService.Outcome.UNDETERMINED;
                item.put("hit", hit);
                item.put("missing", missing);
                String ownHint = hintOf.get(r.getId());
                if (hit) {
                    List<Map<String, Object>> ev = evidence.rowsFor(r, fact);
                    if (!ev.isEmpty()) {
                        item.put("evidence", ev);
                    }
                    if (ownHint != null && !ownHint.isBlank()) {
                        item.put("checkHint", ownHint);
                    }
                } else if (advisory) {
                    String hint = ownHint != null && !ownHint.isBlank()
                            ? ownHint : ADVISORY_DEFAULT_HINT;
                    item.put("advisory", true);
                    item.put("advisorySeverity", "黄");
                    item.put("checkHint", hint);
                    Map<String, Object> adv = new LinkedHashMap<>();
                    adv.put("code", r.getCode());
                    adv.put("policyId", policyOf.get(r.getId()));
                    adv.put("name", r.getName());
                    adv.put("clauseRef", r.getClauseRef());
                    adv.put("missing", missing);
                    adv.put("checkHint", hint);
                    advisories.add(adv);
                }
                anyHit |= hit;
                anyAdvisory |= advisory;
                ruleRows.add(item);
            }
            row.put("rules", ruleRows);
            row.put("status", anyHit ? "HIT" : anyAdvisory ? "ADVISORY" : "PASS");
            points.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> institutionHits = v == null || v.institutionHits() == null
                ? List.of() : v.institutionHits();
        // 主体展示已下线（subject_type 是杜撰字段）；在场政策改为名称列表 + 企业制度命中证据
        out.put("policies", policyRows(v == null || v.policyIds() == null ? List.of() : v.policyIds(),
                institutionHits));
        out.put("applicableSystems", institutionHits);

        out.put("path", path);
        out.put("platform", fact == null ? "" : str(fact.get("platform_type")));
        out.put("points", points);
        out.put("advisories", advisories);
        return out;
    }

    /** 黄灯待人工核查通用提示：规则自身带 checkHint 时优先使用自身提示。 */
    static final String ADVISORY_DEFAULT_HINT = "关键事实未抽取到，无法自动判断，请审核员人工核查";

    /** 在场政策行：{id, name, evidence}，命中企业制度的条目带当事人命中证据。 */
    List<Map<String, Object>> policyRows(List<Long> policyIds, List<Map<String, Object>> institutionHits) {
        Map<Long, List<Map<String, Object>>> evidenceByPolicy = new HashMap<>();
        for (Map<String, Object> hit : institutionHits) {
            Object id = hit.get("policyId");
            if (id instanceof Number n) {
                evidenceByPolicy.computeIfAbsent(n.longValue(), k -> new ArrayList<>()).add(hit);
            }
        }
        Map<Long, String> names = policyNames(policyIds);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Long id : policyIds) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("name", names.getOrDefault(id, "政策 #" + id));
            row.put("evidence", evidenceByPolicy.getOrDefault(id, List.of()));
            rows.add(row);
        }
        return rows;
    }

    /** 政策名只在真实库存里取；连不上库（单测）时回落为 ID 占位。 */
    private Map<Long, String> policyNames(List<Long> policyIds) {
        if (policyIds.isEmpty() || policyMapper == null) {
            return Map.of();
        }
        try {
            Map<Long, String> out = new HashMap<>();
            for (Policy p : policyMapper.selectList(new LambdaQueryWrapper<Policy>().in(Policy::getId, policyIds))) {
                out.put(p.getId(), p.getTitle());
            }
            return out;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    /** 路径推导：按目录声明顺序匹配（角色命中 / 事实字段 in/eq/gte），全不匹配 → UNKNOWN。 */
    String derivePath(Map<String, Object> fact, List<Rule> rules) {
        for (Map.Entry<String, DecisionViewCatalog.PathBean> e : catalog.paths().entrySet()) {
            if (pathMatches(e.getValue(), fact, rules)) {
                return e.getKey();
            }
        }
        return "UNKNOWN";
    }

    private boolean pathMatches(DecisionViewCatalog.PathBean p, Map<String, Object> fact, List<Rule> rules) {
        if (p.getRoleHit() != null
                && rules.stream().noneMatch(r -> p.getRoleHit().equals(r.getDecisionRole()))) {
            return false;
        }
        if (p.getFactIn() != null) {
            for (Map.Entry<String, List<Object>> e : p.getFactIn().entrySet()) {
                Object v = fact == null ? null : fact.get(e.getKey());
                List<Object> candidates = e.getValue() == null ? List.of() : e.getValue();
                if (!candidates.stream().anyMatch(c -> eqVal(v, c))) {
                    return false;
                }
            }
        }
        if (p.getFactEq() != null) {
            for (Map.Entry<String, Object> e : p.getFactEq().entrySet()) {
                if (!eqVal(fact == null ? null : fact.get(e.getKey()), e.getValue())) {
                    return false;
                }
            }
        }
        if (p.getFactGte() != null) {
            for (Map.Entry<String, Object> e : p.getFactGte().entrySet()) {
                Object v = fact == null ? null : fact.get(e.getKey());
                if (!(v instanceof Number n) || e.getValue() == null
                        || n.doubleValue() < Double.parseDouble(String.valueOf(e.getValue()))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 点级适用条件：documentTypes / paths / roleRequired / factEq；不符返回原因维度名。 */
    String applicabilityReason(String pointCode, String path, List<Rule> rules, Map<String, Object> fact) {
        DecisionViewCatalog.ApplicabilityBean app = catalog.applicabilityOf(pointCode);
        if (app == null) {
            return null;
        }
        if (app.getPaths() != null && !app.getPaths().contains(path)) {
            return "path";
        }
        if (app.getRoleRequired() != null
                && rules.stream().noneMatch(r -> app.getRoleRequired().equals(r.getDecisionRole()))) {
            return "role";
        }
        if (app.getFactEq() != null) {
            for (Map.Entry<String, Object> e : app.getFactEq().entrySet()) {
                if (!eqVal(fact == null ? null : fact.get(e.getKey()), e.getValue())) {
                    return e.getKey();
                }
            }
        }
        if (app.getDocumentTypes() != null) {
            String dt = fact == null ? "" : str(fact.get("document_type"));
            if (!app.getDocumentTypes().contains(dt)) {
                return "document_type";
            }
        }
        return null;
    }

    /** 数值统一转 double 比较，其余按字符串比较（与规则引擎 eq 语义一致）。 */
    private static boolean eqVal(Object v, Object expected) {
        if (v instanceof Number a && expected instanceof Number b) {
            return a.doubleValue() == b.doubleValue();
        }
        return String.valueOf(v).equals(String.valueOf(expected));
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
