package com.pcmvp.audit.review;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.overlay.OverlayUnit;
import com.pcmvp.policy.overlay.SuppressedOverlay;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.DroolsEvalService;
import com.pcmvp.rule.service.DroolsEvalService.MaterialGate;
import com.pcmvp.rule.service.HitSeverity;
import com.pcmvp.rule.service.RuleMergeKey;
import com.pcmvp.rule.service.RuleReviewPolicy;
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
 * decisionView 装配器（只读）：评审一笔单据时展示在场政策的命中规则、核查提示与待人工核查事项，
 * 不回写 opinion/hits，判定引擎与 DSL 不动。
 */
@Service
public class DecisionViewAssembler {

    private final RuleSourceMapper sourceMapper;
    private final PolicyMapper policyMapper;
    private final DroolsEvalService eval;
    private final RuleHitEvidence evidence;
    private final ObjectMapper om = new ObjectMapper();

    static final String REASON_MISSING_FACT = "MISSING_FACT";
    static final String REASON_UNVERIFIABLE = "UNVERIFIABLE";
    static final String REASON_EXCEPTION = "EXCEPTION";

    public DecisionViewAssembler(RuleSourceMapper sourceMapper, PolicyMapper policyMapper,
                                 DroolsEvalService eval, RuleHitEvidence evidence) {
        this.sourceMapper = sourceMapper;
        this.policyMapper = policyMapper;
        this.eval = eval;
        this.evidence = evidence;
    }

    /**
     * @param leaseSegment 租赁条线：只装配同条线规则，未命中但仍展示的规则也必须同条线
     */
    public Map<String, Object> assemble(Map<String, Object> fact, AuditVerdict v, List<RuleHit> hits,
                                        String leaseSegment) {
        return assemble(fact, v, hits, leaseSegment, Map.of());
    }

    /**
     * @param contractEvidence 附件抽取返回的字段名/材料内容 → 合同原文依据，用于命中规则悬浮展示违规内容
     */
    public Map<String, Object> assemble(Map<String, Object> fact, AuditVerdict v, List<RuleHit> hits,
                                        String leaseSegment, Map<String, String> contractEvidence) {
        List<Long> policyIds = v == null || v.policyIds() == null ? List.of() : v.policyIds();
        var scoped = inScopeRules(policyIds, leaseSegment);
        Map<String, Object> out = build(fact, v, hits, scoped.rules(), scoped.policyOf(), scoped.hintOf(),
                contractEvidence == null ? Map.of() : contractEvidence);
        out.put("leaseSegment", leaseSegment);
        return out;
    }

    /** 在场规则：已发布且启用的目录场景规则，经 rule_source 过滤出 policyId ∈ 在场政策。
     *  在场政策由 LeaseRuleScope 给出（公共政策全量在场 + 字号命中的企业制度）；
     *  无当事人时引擎跑全部公共政策规则（legacy 路径，policyIds 只含公共政策），视图不过滤，保持与命中一致。 */
    Scoped inScopeRules(List<Long> policyIds, String leaseSegment) {
        List<Rule> all = eval.selectRules("lease", null, leaseSegment);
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
        return build(fact, v, hits, rules, policyOf, hintOf, Map.of());
    }

    Map<String, Object> build(Map<String, Object> fact, AuditVerdict v, List<RuleHit> hits,
                              List<Rule> rules, Map<Long, Long> policyOf, Map<Long, String> hintOf,
                              Map<String, String> contractEvidence) {
        OverlayResult overlay = v == null ? null : v.overlay();
        if (overlay != null && overlay.units() != null && !overlay.units().isEmpty()) {
            return buildOverlay(fact, v, hits, rules, policyOf, hintOf, overlay, contractEvidence);
        }
        Set<String> hitCodes = hits == null ? Set.of()
                : hits.stream().map(RuleHit::getCode).collect(Collectors.toSet());
        MaterialGate gate = eval.materialGate(rules, fact);
        List<Map<String, Object>> hitRules = new ArrayList<>();
        List<Map<String, Object>> missingAdvisories = new ArrayList<>();
        List<Map<String, Object>> hitAdvisories = new ArrayList<>();
        List<Map<String, Object>> unhitRules = new ArrayList<>();
        for (Rule r : rules) {
            boolean hit = hitCodes.contains(r.getCode());
            String ownHint = hintOf.get(r.getId());
            String severity = severityOf(r);
            if (hit) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("code", r.getCode());
                item.put("policyId", policyOf.get(r.getId()));
                item.put("name", r.getName());
                item.put("clauseRef", r.getClauseRef());
                item.put("severity", severity);
                item.put("hit", true);
                item.put("missing", List.of());
                List<Map<String, Object>> ev = evidence.rowsFor(r, fact);
                if (!ev.isEmpty()) {
                    item.put("evidence", ev);
                }
                Map<String, Object> violation = evidence.violationFor(r, fact, contractEvidence);
                if (violation != null) {
                    item.put("violation", violation);
                }
                if (HitSeverity.isYellow(severity)) {
                    String reason = yellowHitReason(r, ownHint);
                    String hint = nonBlank(ownHint) ? ownHint.trim() : defaultYellowHitHint(r, reason);
                    item.put("reason", reason);
                    item.put("checkHint", hint);
                    Map<String, Object> adv = baseAdv(r, policyOf, severity);
                    adv.put("reason", reason);
                    adv.put("hit", true);
                    adv.put("missing", List.of());
                    adv.put("checkHint", hint);
                    if (!ev.isEmpty()) {
                        adv.put("evidence", ev);
                    }
                    if (violation != null) {
                        adv.put("violation", violation);
                    }
                    hitAdvisories.add(adv);
                }
                // 红灯命中明确违规，不携带 checkHint
                hitRules.add(item);
                continue;
            }
            // 表单路径引擎没算缺字段，装配器补算；已执行未命中 missing 为空
            DroolsEvalService.Outcome outcome = eval.outcome(r, fact, gate);
            if (outcome == DroolsEvalService.Outcome.UNDETERMINED) {
                List<String> missing = eval.missingFields(r, fact);
                List<String> missingLabels = missing.stream().map(this::missingLabel).toList();
                String hint = nonBlank(ownHint) ? ownHint.trim() : missingFactHint(r, missingLabels);
                Map<String, Object> adv = baseAdv(r, policyOf, severity);
                adv.put("reason", REASON_MISSING_FACT);
                adv.put("missing", missing);
                adv.put("missingLabels", missingLabels);
                adv.put("checkHint", hint);
                missingAdvisories.add(adv);
            } else if (outcome == DroolsEvalService.Outcome.NO_MATCH) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("code", r.getCode());
                row.put("policyId", policyOf.get(r.getId()));
                row.put("name", r.getName());
                row.put("clauseRef", r.getClauseRef());
                row.put("reviewRequired", RuleReviewPolicy.requiresReview(r.getReviewRequired()));
                unhitRules.add(row);
            }
        }
        List<Map<String, Object>> advisories = new ArrayList<>();
        advisories.addAll(missingAdvisories);
        advisories.addAll(hitAdvisories);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> institutionHits = v == null || v.institutionHits() == null
                ? List.of() : v.institutionHits();
        // 主体展示已下线（subject_type 是杜撰字段）；在场政策改为名称列表 + 企业制度命中证据
        out.put("policies", policyRows(v == null || v.policyIds() == null ? List.of() : v.policyIds(),
                institutionHits));
        out.put("applicableSystems", institutionHits);
        out.put("hitRules", hitRules);
        out.put("advisories", advisories);
        out.put("unhitRules", unhitRules);
        return out;
    }

    /** 租赁分层叠加：按执行单元装配，被压制的公司规则不单独亮灯，只进 overlays / overlayAnomalies。 */
    private Map<String, Object> buildOverlay(Map<String, Object> fact, AuditVerdict v, List<RuleHit> hits,
                                             List<Rule> rules, Map<Long, Long> policyOf,
                                             Map<Long, String> hintOf, OverlayResult overlay,
                                             Map<String, String> contractEvidence) {
        List<Map<String, Object>> hitRules = new ArrayList<>();
        List<Map<String, Object>> missingAdvisories = new ArrayList<>();
        List<Map<String, Object>> hitAdvisories = new ArrayList<>();
        List<Map<String, Object>> unhitRules = new ArrayList<>();
        Set<String> hitCodes = hits == null ? Set.of()
                : hits.stream().map(RuleHit::getCode).collect(Collectors.toSet());
        List<Rule> gateRules = new ArrayList<>();
        for (OverlayUnit unit : overlay.units()) {
            if (unit.executionRule() != null) gateRules.add(unit.executionRule());
            if (unit.baselineRule() != null) gateRules.add(unit.baselineRule());
        }
        MaterialGate gate = eval.materialGate(gateRules, fact);
        for (OverlayUnit unit : overlay.units()) {
            Rule exec = unit.executionRule();
            if (exec == null) continue;
            String code = exec.getCode();
            String ownHint = exec.getId() == null ? null : hintOf.get(exec.getId());
            String baselineHint = unit.baselineRule() == null ? null
                    : hintOf.get(unit.baselineRule().getId());
            if (!nonBlank(baselineHint) && unit.baselineRule() != null) {
                baselineHint = unit.baselineRule().getCheckHint();
            }
            String severity = severityOf(exec);
            DroolsEvalService.Outcome outcome = overlay.outcomeByExecCode().get(code);
            if (outcome == null) {
                outcome = hitCodes.contains(code) ? DroolsEvalService.Outcome.MATCH
                        : eval.outcome(exec, fact, gate);
            }
            if (outcome == DroolsEvalService.Outcome.MATCH) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("code", code);
                item.put("policyId", policyOf.get(exec.getId()));
                item.put("name", exec.getName());
                item.put("clauseRef", exec.getClauseRef());
                item.put("severity", severity);
                item.put("hit", true);
                item.put("missing", List.of());
                List<Map<String, Object>> ev = evidence.rowsFor(exec, fact);
                if (!ev.isEmpty()) item.put("evidence", ev);
                Map<String, Object> violation = evidence.violationFor(exec, fact, contractEvidence);
                if (violation != null) item.put("violation", violation);
                putOverlayFields(item, unit, policyOf, overlay);
                if (HitSeverity.isYellow(severity)) {
                    String reason = yellowHitReason(exec, ownHint);
                    String hint = nonBlank(ownHint) ? ownHint.trim()
                            : (nonBlank(baselineHint) ? baselineHint.trim() : defaultYellowHitHint(exec, reason));
                    item.put("reason", reason);
                    item.put("checkHint", hint);
                    Map<String, Object> adv = baseAdv(exec, policyOf, severity);
                    adv.put("reason", reason);
                    adv.put("hit", true);
                    adv.put("missing", List.of());
                    adv.put("checkHint", hint);
                    if (!ev.isEmpty()) adv.put("evidence", ev);
                    if (violation != null) adv.put("violation", violation);
                    putOverlayFields(adv, unit, policyOf, overlay);
                    hitAdvisories.add(adv);
                }
                hitRules.add(item);
                continue;
            }
            if (outcome == DroolsEvalService.Outcome.UNDETERMINED) {
                List<String> missing = overlay.missingByExecCode().get(code);
                if (missing == null) missing = eval.missingFields(exec, fact);
                List<String> missingLabels = missing.stream().map(this::missingLabel).toList();
                String hint = nonBlank(ownHint) ? ownHint.trim() : missingFactHint(exec, missingLabels);
                Map<String, Object> adv = baseAdv(exec, policyOf, severity);
                adv.put("reason", REASON_MISSING_FACT);
                adv.put("missing", missing);
                adv.put("missingLabels", missingLabels);
                adv.put("checkHint", hint);
                putOverlayFields(adv, unit, policyOf, overlay);
                missingAdvisories.add(adv);
            } else {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("code", code);
                row.put("policyId", policyOf.get(exec.getId()));
                row.put("name", exec.getName());
                row.put("clauseRef", exec.getClauseRef());
                row.put("reviewRequired", RuleReviewPolicy.requiresReview(exec.getReviewRequired()));
                putOverlayFields(row, unit, policyOf, overlay);
                unhitRules.add(row);
            }
        }
        List<Map<String, Object>> advisories = new ArrayList<>();
        advisories.addAll(missingAdvisories);
        advisories.addAll(hitAdvisories);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> institutionHits = v == null || v.institutionHits() == null
                ? List.of() : v.institutionHits();
        out.put("policies", policyRows(v == null || v.policyIds() == null ? List.of() : v.policyIds(),
                institutionHits));
        out.put("applicableSystems", institutionHits);
        out.put("hitRules", hitRules);
        out.put("advisories", advisories);
        out.put("unhitRules", unhitRules);
        out.put("overlayAnomalies", overlayAnomalies(overlay, policyOf));
        return out;
    }

    private void putOverlayFields(Map<String, Object> row, OverlayUnit unit,
                                  Map<Long, Long> policyOf, OverlayResult overlay) {
        Rule exec = unit.executionRule();
        String tier = unit.tier() != null && !unit.tier().isBlank() ? unit.tier()
                : RuleMergeKey.tier(exec == null ? null : exec.getOwnerCompanyKey());
        row.put("tier", tier);
        String owner = unit.ownerCompanyKey();
        if ((owner == null || owner.isBlank()) && exec != null) owner = exec.getOwnerCompanyKey();
        row.put("ownerCompanyKey", nonBlank(owner) ? owner.trim() : null);
        row.put("obligationKey", unit.obligationKey());
        row.put("branchKey", unit.branchKey());
        row.put("baseline", baselineRow(unit.baselineRule(), policyOf));
        row.put("baselineRelation", unit.baselineRelation());
        String execCode = exec == null ? null : exec.getCode();
        row.put("baselineHit", execCode == null ? false
                : overlay.baselineHitByExecCode().getOrDefault(execCode, false));
        row.put("overlays", overlayRows(unit.suppressedOverlays()));
    }

    private Map<String, Object> baselineRow(Rule baseline, Map<Long, Long> policyOf) {
        if (baseline == null) return null;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", baseline.getId());
        row.put("code", baseline.getCode());
        row.put("name", baseline.getName());
        row.put("policyId", policyOf.get(baseline.getId()));
        String tier = baseline.getTier() != null && !baseline.getTier().isBlank()
                ? baseline.getTier() : RuleMergeKey.tier(baseline.getOwnerCompanyKey());
        row.put("tier", tier);
        row.put("clauseRef", baseline.getClauseRef());
        row.put("severity", severityOf(baseline));
        return row;
    }

    private List<Map<String, Object>> overlayRows(List<SuppressedOverlay> overlays) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (overlays == null) return out;
        for (SuppressedOverlay suppressed : overlays) {
            if (suppressed == null || suppressed.rule() == null) continue;
            Rule rule = suppressed.rule();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", rule.getCode());
            row.put("name", rule.getName());
            String owner = nonBlank(suppressed.ownerCompanyKey()) ? suppressed.ownerCompanyKey().trim()
                    : rule.getOwnerCompanyKey();
            row.put("ownerCompanyKey", owner);
            row.put("relation", suppressed.relation());
            row.put("anomaly", suppressed.anomaly());
            out.add(row);
        }
        return out;
    }

    private List<Map<String, Object>> overlayAnomalies(OverlayResult overlay, Map<Long, Long> policyOf) {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new java.util.LinkedHashSet<>();
        for (OverlayUnit unit : overlay.units()) {
            for (SuppressedOverlay suppressed : unit.suppressedOverlays()) {
                if (suppressed == null || suppressed.rule() == null) continue;
                Rule rule = suppressed.rule();
                String key = rule.getId() != null ? "id:" + rule.getId() : "code:" + rule.getCode();
                if (!seen.add(key)) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("code", rule.getCode());
                row.put("name", rule.getName());
                String owner = nonBlank(suppressed.ownerCompanyKey()) ? suppressed.ownerCompanyKey().trim()
                        : rule.getOwnerCompanyKey();
                row.put("ownerCompanyKey", owner);
                row.put("relation", suppressed.relation());
                row.put("anomaly", suppressed.anomaly());
                Rule baseline = unit.baselineRule();
                if (baseline != null) {
                    Map<String, Object> b = new LinkedHashMap<>();
                    b.put("id", baseline.getId());
                    b.put("code", baseline.getCode());
                    b.put("name", baseline.getName());
                    b.put("policyId", policyOf.get(baseline.getId()));
                    row.put("baseline", b);
                } else {
                    row.put("baseline", null);
                }
                out.add(row);
            }
        }
        return out;
    }

    private Map<String, Object> baseAdv(Rule r, Map<Long, Long> policyOf, String severity) {
        Map<String, Object> adv = new LinkedHashMap<>();
        adv.put("code", r.getCode());
        adv.put("policyId", policyOf.get(r.getId()));
        adv.put("name", r.getName());
        adv.put("clauseRef", r.getClauseRef());
        adv.put("severity", severity);
        return adv;
    }

    private static String severityOf(Rule r) {
        return HitSeverity.fromReviewRequired(r.getReviewRequired());
    }

    private static boolean nonBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** 黄灯命中来源：核验状态待确认（UNVERIFIABLE/UNVERIFIED）或例外待核实（例外/授权/但书分支）。 */
    private String yellowHitReason(Rule r, String ownHint) {
        String dsl = r.getDsl() == null ? "" : r.getDsl();
        if (dsl.contains("UNVERIFIABLE") || dsl.contains("UNVERIFIED")) {
            return REASON_UNVERIFIABLE;
        }
        String text = (r.getName() == null ? "" : r.getName()) + " "
                + (ownHint == null ? "" : ownHint);
        if (text.contains("例外") || text.contains("授权") || text.contains("但书") || text.contains("放宽")) {
            return REASON_EXCEPTION;
        }
        if (dsl.contains("_lawfulness")) {
            return REASON_UNVERIFIABLE;
        }
        return REASON_UNVERIFIABLE;
    }

    private String defaultYellowHitHint(Rule r, String reason) {
        String name = nonBlank(r.getName()) ? r.getName() : r.getCode();
        String ref = nonBlank(r.getClauseRef()) ? "（依据" + r.getClauseRef() + "）" : "";
        if (REASON_EXCEPTION.equals(reason)) {
            return "命中规则「" + name + "」" + ref + "属例外待核实情形，请人工核实是否属于合法例外。";
        }
        return "命中规则「" + name + "」" + ref + "，请人工核实相关核验状态后确认是否违规。";
    }

    /** 缺失事实的中文字段标签：材料条件用材料名，其余复用 OpinionComposer 字段中文名。 */
    private String missingLabel(String key) {
        if (key == null) return "";
        if (key.startsWith("material_content:")) {
            String rest = key.substring("material_content:".length());
            int idx = rest.indexOf(':');
            String material = idx < 0 ? rest : rest.substring(0, idx);
            return "材料「" + material + "」应写明的内容";
        }
        if (key.startsWith("material:")) {
            return "材料「" + key.substring("material:".length()) + "」";
        }
        return OpinionComposer.fieldLabel(key);
    }

    private String missingFactHint(Rule r, List<String> missingLabels) {
        StringBuilder sb = new StringBuilder();
        if (!missingLabels.isEmpty()) {
            sb.append("缺少关键事实：").append(String.join("、", missingLabels)).append("。");
        } else {
            sb.append("关键事实待补充。");
        }
        String name = nonBlank(r.getName()) ? r.getName() : r.getCode();
        sb.append("针对规则「").append(name).append("」");
        if (nonBlank(r.getClauseRef())) {
            sb.append("（依据").append(r.getClauseRef()).append("）");
        }
        sb.append("，请核实并补充上述字段后重新判定。");
        return sb.toString();
    }

    /** 黄灯待人工核查提示常量（兼容旧引用）：具体提示按缺失字段与规则信息生成。 */
    static final String ADVISORY_DEFAULT_HINT = "请核实并补充上述字段后重新判定";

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
}
