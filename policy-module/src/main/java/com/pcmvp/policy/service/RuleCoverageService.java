package com.pcmvp.policy.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.ClauseItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 条款级规则生成台账。
 *
 * <p>拆解时每条条款都必须有去向：要么生成了规则（outcome=generated），要么写清为什么没有规则
 * （outcome=gap + reason_code）。这样"某条法条存在但暂时无法生成规则"在页面上可见、可追踪，
 * 而不是静默消失，也不需要把"没有规则"伪装成一条 rejected 规则。
 */
@Service
public class RuleCoverageService {

    private static final Logger log = LoggerFactory.getLogger(RuleCoverageService.class);

    /** 一次未生成规则的判定结果。 */
    public record GapInfo(String reasonCode, String detail, List<String> missingFields, String attemptedDsl) {
        public static GapInfo invalidDsl(String detail, String attemptedDsl) {
            return new GapInfo("invalid_dsl", detail, List.of(), attemptedDsl);
        }

        public static GapInfo evidenceMismatch(String detail, String attemptedDsl) {
            return new GapInfo("evidence_mismatch", detail, List.of(), attemptedDsl);
        }

        public static GapInfo systemError(String detail) {
            return new GapInfo("system_error", detail, List.of(), null);
        }
    }

    private static final Map<String, List<String>> FIELD_HINTS = new LinkedHashMap<>();

    static {
        FIELD_HINTS.put("lease_method", List.of("招租", "公开", "非公开", "竞价", "交易平台"));
        FIELD_HINTS.put("property_status", List.of("查封", "危房", "权属", "纠纷", "共有", "抵押", "危险建筑"));
        FIELD_HINTS.put("funding_source", List.of("财政资金", "融资租入", "资金来源"));
        FIELD_HINTS.put("platform_type", List.of("交易平台", "进场", "挂牌"));
        FIELD_HINTS.put("bid_base_type", List.of("底价", "指导价", "评估底价"));
        FIELD_HINTS.put("bidder_count", List.of("报名", "意向承租方"));
        FIELD_HINTS.put("public_notice_days", List.of("公示"));
        FIELD_HINTS.put("original_base_rent", List.of("原底价", "原招租底价"));
        FIELD_HINTS.put("price_cut_ratio", List.of("降价", "下调"));
        FIELD_HINTS.put("cumulative_price_cut", List.of("累计降价"));
        FIELD_HINTS.put("sublease_clause", List.of("转租"));
        FIELD_HINTS.put("lease_term_months", List.of("期限", "租期", "年限", "租期届满"));
        FIELD_HINTS.put("appraised_rent", List.of("评估", "底价", "价格", "定价"));
        FIELD_HINTS.put("monthly_rent", List.of("租金"));
        FIELD_HINTS.put("deposit_amount", List.of("押金", "保证金"));
        FIELD_HINTS.put("rent_arrears", List.of("欠租", "拖欠"));
        FIELD_HINTS.put("lease_area_sqm", List.of("面积", "平方米"));
        FIELD_HINTS.put("contract_end_date", List.of("到期", "期满", "续租", "续签"));
        FIELD_HINTS.put("supervisor_approval_no", List.of("批复", "审批"));
        FIELD_HINTS.put("fiscal_filing_no", List.of("备案"));
        FIELD_HINTS.put("investor_approval_no", List.of("出资单位", "管理人审批"));
        FIELD_HINTS.put("city_approval_no", List.of("政府同意"));
        FIELD_HINTS.put("change_type", List.of("变更"));
        FIELD_HINTS.put("contract_terms_complete", List.of("合同内容", "合同条款", "修缮", "安全责任"));
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper om;

    public RuleCoverageService(JdbcTemplate jdbc, ObjectMapper om) {
        this.jdbc = jdbc;
        this.om = om;
    }

    /** 重新拆解前清空该政策的台账（人工处置结论也一并重置，避免指向已失效条款）。 */
    @Transactional
    public void reset(Long policyId) {
        int n = jdbc.update("DELETE FROM clause_rule_status WHERE policy_id = ?", policyId);
        if (n > 0) {
            log.info("rule coverage reset policyId={} rows={}", policyId, n);
        }
    }

    /**
     * 为每条条款写一行结果。
     *
     * @param ruleClauseIds 本次真正落库的规则对应条款
     * @param explicitGaps  生成过程中被拦下的条款及原因（invalid_dsl / system_error）
     */
    @Transactional
    public void backfill(Long policyId, List<Clause> clauses, Set<Long> ruleClauseIds,
                         Map<Long, GapInfo> explicitGaps, String promptVersion) {
        if (clauses == null || clauses.isEmpty()) {
            return;
        }
        int generated = 0;
        int gap = 0;
        for (Clause c : clauses) {
            if (ruleClauseIds != null && c.getId() != null && ruleClauseIds.contains(c.getId())) {
                upsertGenerated(policyId, c, promptVersion);
                generated++;
                continue;
            }
            GapInfo gapInfo = explicitGaps == null ? null : explicitGaps.get(c.getId());
            if (gapInfo == null) {
                gapInfo = classify(c);
            }
            upsertGap(policyId, c, gapInfo, promptVersion);
            gap++;
        }
        log.info("rule coverage persisted policyId={} clauses={} generated={} gap={}",
                policyId, clauses.size(), generated, gap);
    }

    /** 项级台账：每个 clause_item 都必须有一行。 */
    @Transactional
    public void backfillItems(Long policyId, List<Clause> clauses, List<ClauseItem> items,
                              Set<Long> ruleItemIds, Map<Long, GapInfo> explicitGaps,
                              String promptVersion) {
        if (items == null || items.isEmpty()) {
            return;
        }
        Map<Long, Clause> clauseMap = new LinkedHashMap<>();
        if (clauses != null) {
            for (Clause c : clauses) clauseMap.put(c.getId(), c);
        }
        int generated = 0;
        int gap = 0;
        for (ClauseItem item : items) {
            Clause clause = clauseMap.get(item.getClauseId());
            boolean hasRule = ruleItemIds != null && item.getId() != null && ruleItemIds.contains(item.getId());
            String disposition = dispositionFor(item, clause, hasRule);
            if (hasRule) {
                upsertItem(policyId, clause, item, "RULE", "generated", null, null, null, null, promptVersion);
                generated++;
                continue;
            }
            GapInfo gapInfo = explicitGaps == null ? null : explicitGaps.get(item.getId());
            if (gapInfo == null) {
                gapInfo = gapFor(disposition, item, clause);
            } else if (!"NOT_APPLICABLE".equals(disposition) && !"MANUAL".equals(disposition)
                    && !"GATE".equals(disposition)) {
                disposition = "CHECKLIST";
            }
            upsertItem(policyId, clause, item, disposition, "gap", gapInfo.reasonCode(), gapInfo.detail(),
                    writeJson(gapInfo.missingFields()), gapInfo.attemptedDsl(), promptVersion);
            gap++;
        }
        log.info("rule coverage persisted policyId={} items={} generatedRules={} nonRule={}",
                policyId, items.size(), generated, gap);
    }

    private void upsertItem(Long policyId, Clause c, ClauseItem item, String disposition, String outcome,
                            String reasonCode, String detail, String missingFields, String attemptedDsl,
                            String promptVersion) {
        jdbc.update("""
                INSERT INTO clause_rule_status
                  (policy_id, clause_id, item_id, item_no, role, clause_no, clause_title, chapter_path,
                   domain, clause_type, disposition, outcome, reason_code, reason_detail, missing_fields,
                   attempted_dsl, prompt_version, decided_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ai')
                ON CONFLICT (policy_id, clause_id, item_id) DO UPDATE SET
                   disposition = EXCLUDED.disposition,
                   outcome = EXCLUDED.outcome,
                   reason_code = EXCLUDED.reason_code,
                   reason_detail = EXCLUDED.reason_detail,
                   missing_fields = EXCLUDED.missing_fields,
                   attempted_dsl = EXCLUDED.attempted_dsl,
                   prompt_version = EXCLUDED.prompt_version,
                   decided_by = 'ai'
                WHERE clause_rule_status.decided_by IS DISTINCT FROM 'human'
                """,
                policyId, item.getClauseId(), item.getId(), item.getItemNo(), item.getRole(),
                c == null ? "" : c.getClauseNo(), c == null ? null : c.getTitle(),
                c == null ? null : c.getPath(), c == null ? null : c.getDomain(),
                c == null ? null : c.getClauseType(), disposition,
                outcome, reasonCode, detail, missingFields, attemptedDsl, promptVersion);
    }

    public static final Set<String> GATE_CLAUSES = Set.of(
            "第四条", "第五条", "第七条", "第三十六条");
    public static final Set<String> NA_CLAUSES = Set.of(
            "第一条", "第二条", "第三条", "第九条", "第十条", "第三十七条", "第三十八条");
    public static final Set<String> CHECKLIST_CLAUSES = Set.of(
            "第十三条", "第十五条", "第十六条", "第十八条", "第十九条", "第二十条", "第二十一条",
            "第二十五条", "第二十八条", "第三十条");
    public static final Set<String> MANUAL_CLAUSES = Set.of(
            "第八条", "第二十二条", "第二十三条", "第二十四条", "第三十一条", "第三十二条", "第三十三条",
            "第三十四条");
    public static final Set<String> RULE_CLAUSES = Set.of(
            "第六条", "第十一条", "第十二条", "第十四条", "第十七条", "第二十六条",
            "第二十七条", "第二十九条", "第三十五条");

    /** P0 处置：每个条款项只允许一种去向，未映射才算 UNSUPPORTED。 */
    public String dispositionFor(ClauseItem item, Clause clause, boolean hasRule) {
        if (hasRule) return "RULE";
        String role = item.getRole() == null ? "" : item.getRole();
        String article = clause == null || clause.getClauseNo() == null ? "" : clause.getClauseNo();
        if (ClauseItem.DEFINITION.equals(role) || "0".equals(item.getItemNo())) return "NOT_APPLICABLE";
        if (GATE_CLAUSES.contains(article)) return "GATE";
        if (ClauseItem.PERMISSION.equals(role)) {
            return "第十二条".equals(article) ? "PREDICATE" : "NOT_APPLICABLE";
        }
        if ("第二十一条".equals(article)) {
            String no = item.getItemNo() == null ? "" : item.getItemNo().replaceAll("\\s+", "");
            // 第（十四）项“其他条款”为可选，不计入合同必备条款完整性。
            if (no.startsWith("（十四）")) return "NOT_APPLICABLE";
            return "CHECKLIST";
        }
        if (NA_CLAUSES.contains(article)) return "NOT_APPLICABLE";
        if (MANUAL_CLAUSES.contains(article)) {
            if ("第二十三条".equals(article)) {
                String text = item.getItemText() == null ? "" : item.getItemText();
                if (text.contains("转租") || text.contains("逾期不支付租金")) return "CHECKLIST";
            }
            return "MANUAL";
        }
        if (CHECKLIST_CLAUSES.contains(article)) return "CHECKLIST";
        if (RULE_CLAUSES.contains(article)) return "CHECKLIST";
        if (ClauseItem.PROCEDURE.equals(role)) return "CHECKLIST";
        return "MANUAL";
    }

    private GapInfo gapFor(String disposition, ClauseItem item, Clause clause) {
        String no = item == null || item.getItemNo() == null ? "" : item.getItemNo().replaceAll("\\s+", "");
        String article = clause == null || clause.getClauseNo() == null ? "" : clause.getClauseNo();
        if ("NOT_APPLICABLE".equals(disposition)) {
            if ("0".equals(no)) {
                return new GapInfo("parent_item", "父项/条款标题，不单独判定", List.of(), null);
            }
            if ("第二十一条".equals(article) && no.startsWith("（十四）")) {
                return new GapInfo("optional_clause",
                        "第（十四）项“其他条款”为可选，不计入合同必备条款完整性", List.of(), null);
            }
        }
        if ("CHECKLIST".equals(disposition) && "第十五条".equals(article)) {
            return new GapInfo("checklist",
                    "申报材料/程序项暂无可判定字段，转人工核查清单", List.of(), null);
        }
        return switch (disposition) {
            case "GATE" -> new GapInfo("gate",
                    "适用范围/交易方式判断，先于违规规则执行", List.of(), null);
            case "PREDICATE" -> new GapInfo("permission_covered",
                    "合法情形/例外项，由 NONPUBLIC_LAWFUL 谓词覆盖", List.of(), null);
            case "CHECKLIST" -> new GapInfo("checklist",
                    "流程/材料/合同条款/待规则化项，转人工核查清单", List.of(), null);
            case "MANUAL" -> new GapInfo("manual",
                    "罚则/监督/履约行为，需人工核查", List.of(), null);
            case "NOT_APPLICABLE" -> new GapInfo("not_applicable",
                    "定义/范围/职责/附则，不生成规则", List.of(), null);
            default -> new GapInfo("unsupported",
                    "未映射处置，需补充规则目录", List.of(), null);
        };
    }

    private GapInfo classifyItem(ClauseItem item) {
        String role = item.getRole() == null ? "" : item.getRole();
        String text = item.getItemText() == null ? "" : item.getItemText();
        if (ClauseItem.DEFINITION.equals(role)) {
            return new GapInfo("definitional", "定义性/原则性条款项，本身不构成可判定的违规条件", List.of(), null);
        }
        if (ClauseItem.OPEN_LIST.equals(role)) {
            return new GapInfo("open_list", "开放列举（包括但不限于/其他），无法穷尽，转人工核查", List.of(), null);
        }
        if (ClauseItem.PERMISSION.equals(role)) {
            return new GapInfo("permission_not_covered",
                    "合法情形/例外项：不能直接生成命中规则，需由谓词或分支要件覆盖", List.of(), null);
        }
        if (ClauseItem.PROCEDURE.equals(role)) {
            return new GapInfo("procedure", "程序性条款项：当前规则引擎没有对应的流程事实，建议转核查清单", List.of(), null);
        }
        List<String> fields = suggestFields(text);
        String detail = fields.isEmpty()
                ? "未生成规则：规则生成未覆盖该项，需人工确认可判定条件"
                : "未生成规则：缺少字段 " + String.join("、", fields);
        return new GapInfo("missing_field", detail, fields, null);
    }

    private void upsertGenerated(Long policyId, Clause c, String promptVersion) {
        upsert(policyId, c, "generated", null, null, null, null, promptVersion);
    }

    private void upsertGap(Long policyId, Clause c, GapInfo gap, String promptVersion) {
        upsert(policyId, c, "gap", gap.reasonCode(), gap.detail(),
                writeJson(gap.missingFields()), gap.attemptedDsl(), promptVersion);
    }

    private void upsert(Long policyId, Clause c, String outcome, String reasonCode, String detail,
                        String missingFields, String attemptedDsl, String promptVersion) {
        jdbc.update("""
                INSERT INTO clause_rule_status
                  (policy_id, clause_id, clause_no, clause_title, chapter_path, domain, clause_type,
                   outcome, reason_code, reason_detail, missing_fields, attempted_dsl, prompt_version, decided_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ai')
                ON CONFLICT (policy_id, clause_id) DO UPDATE SET
                   outcome = EXCLUDED.outcome,
                   reason_code = EXCLUDED.reason_code,
                   reason_detail = EXCLUDED.reason_detail,
                   missing_fields = EXCLUDED.missing_fields,
                   attempted_dsl = EXCLUDED.attempted_dsl,
                   prompt_version = EXCLUDED.prompt_version,
                   decided_by = 'ai'
                WHERE clause_rule_status.disposition = 'pending'
                """,
                policyId, c.getId(), c.getClauseNo(), c.getTitle(), c.getPath(), c.getDomain(),
                c.getClauseType(), outcome, reasonCode, detail, missingFields, attemptedDsl, promptVersion);
    }

    /**
     * 未生成规则时的确定性归因。宁可归为"需人工判定"，也不要给一条恒真规则。
     */
    GapInfo classify(Clause c) {
        String content = c.getContent() == null ? "" : c.getContent();
        String type = c.getClauseType() == null ? "" : c.getClauseType().toLowerCase(Locale.ROOT);
        List<String> fields = suggestFields(content);

        if (type.contains("forbid")) {
            String detail = fields.isEmpty()
                    ? "禁止性条款未生成规则：缺少可判定字段，需补充事实字段或人工建规则"
                    : "禁止性条款未生成规则：缺少字段 " + String.join("、", fields);
            return new GapInfo("missing_field", detail, fields, null);
        }
        if (type.contains("procedure") || containsAny(content, "报批", "报备", "备案", "征询", "审议",
                "会议", "申请", "办理", "程序", "签订之日起")) {
            return new GapInfo("procedure", "程序性条款：当前规则引擎没有对应的流程事实，建议转核查清单", List.of(), null);
        }
        if (containsAny(content, "本办法所称", "是指", "包括但不限于", "适用于", "起实施", "负责解释")) {
            return new GapInfo("definitional", "定义性/原则性条款，本身不构成可判定的违规条件", List.of(), null);
        }
        if (containsAny(content, "拆分", "多次", "连续", "累计", "期满", "到期", "重新招租", "续租")) {
            return new GapInfo("aggregate", "需跨合同或时间聚合判定，单条事实 DSL 无法表达（建议做巡检规则）",
                    List.of(), null);
        }
        if (c.getDomain() == null || "general".equals(c.getDomain())) {
            return new GapInfo("definitional", "综合管理条款，未归入可判定业务域", List.of(), null);
        }
        String detail = fields.isEmpty()
                ? "未生成规则：规则生成未覆盖该条款，需人工确认可判定条件"
                : "未生成规则：缺少字段 " + String.join("、", fields);
        return new GapInfo("missing_field", detail, fields, null);
    }

    private List<String> suggestFields(String content) {
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, List<String>> e : FIELD_HINTS.entrySet()) {
            for (String kw : e.getValue()) {
                if (content.contains(kw)) {
                    out.add(e.getKey());
                    break;
                }
            }
            if (out.size() >= 4) {
                break;
            }
        }
        return new ArrayList<>(out);
    }

    private static boolean containsAny(String text, String... words) {
        for (String w : words) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    /** 覆盖率汇总 + 项级明细，供政策详情页"规则/未生成条款项"两个视图使用。 */
    public Map<String, Object> coverage(Long policyId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT s.clause_id, s.clause_no, s.clause_title, s.chapter_path, s.domain, s.clause_type,
                       s.item_id, s.item_no, s.role, s.disposition,
                       s.outcome, s.reason_code, s.reason_detail, s.missing_fields, s.attempted_dsl,
                       s.disposition_note, s.prompt_version,
                       i.item_text,
                       LEFT(COALESCE(c.content, ''), 500) AS content
                FROM clause_rule_status s
                JOIN clause c ON c.id = s.clause_id
                LEFT JOIN clause_item i ON i.id = s.item_id
                WHERE s.policy_id = ?
                ORDER BY c.id, COALESCE(i.seq, 0)
                """, policyId);

        int total = rows.size();
        int generated = 0;
        int definitional = 0;
        int openList = 0;
        Map<String, Integer> byReason = new LinkedHashMap<>();
        Map<String, Integer> byRole = new LinkedHashMap<>();
        Map<String, Integer> byDisposition = new LinkedHashMap<>();
        List<Map<String, Object>> detail = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String outcome = String.valueOf(r.get("outcome"));
            String reason = r.get("reason_code") == null ? null : String.valueOf(r.get("reason_code"));
            String disposition = r.get("disposition") == null ? "UNSUPPORTED" : String.valueOf(r.get("disposition"));
            if ("generated".equals(outcome)) {
                generated++;
            } else if ("definitional".equals(reason)) {
                definitional++;
            } else if ("open_list".equals(reason)) {
                openList++;
            }
            if (reason != null) {
                byReason.merge(reason, 1, Integer::sum);
            }
            if (r.get("role") != null) {
                byRole.merge(String.valueOf(r.get("role")), 1, Integer::sum);
            }
            byDisposition.merge(disposition, 1, Integer::sum);
            Map<String, Object> item = new LinkedHashMap<>(r);
            item.put("missing_fields", readJsonList((String) r.get("missing_fields")));
            detail.add(item);
        }
        int ruleable = Math.max(0, total - definitional - openList);
        double rate = ruleable == 0 ? 0 : Math.round(generated * 1000d / ruleable) / 10d;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policyId", policyId);
        out.put("total", total);
        out.put("generated", generated);
        out.put("gap", byDisposition.getOrDefault("UNSUPPORTED", 0));
        out.put("ruleable", ruleable);
        out.put("coverageRate", rate);
        out.put("byReason", byReason);
        out.put("byRole", byRole);
        out.put("byDisposition", byDisposition);
        out.put("rows", detail);
        return out;
    }

    /** 预填标注表：每条 item 一行，带建议处置、原因、缺失字段。 */
    public List<Map<String, Object>> annotationRows(Long policyId) {
        return jdbc.queryForList("""
                SELECT c.clause_no AS article, i.item_no, i.role, i.item_text,
                       COALESCE(s.disposition, 'UNSUPPORTED') AS disposition,
                       s.reason_code, s.reason_detail, s.missing_fields
                FROM clause_item i
                JOIN clause c ON c.id = i.clause_id
                LEFT JOIN clause_rule_status s ON s.item_id = i.id
                WHERE i.policy_id = ?
                ORDER BY i.clause_id, i.seq
                """, policyId);
    }

    public String annotationCsv(Long policyId) {
        StringBuilder sb = new StringBuilder();
        sb.append("条款,项号,角色,建议处置,原因,缺失字段,原文\n");
        for (Map<String, Object> r : annotationRows(policyId)) {
            sb.append(csv(r.get("article"))).append(',')
                    .append(csv(r.get("item_no"))).append(',')
                    .append(csv(r.get("role"))).append(',')
                    .append(csv(r.get("disposition"))).append(',')
                    .append(csv(r.get("reason_code"))).append(',')
                    .append(csv(r.get("missing_fields"))).append(',')
                    .append(csv(r.get("item_text"))).append('\n');
        }
        return sb.toString();
    }

    private static String csv(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v).replace("\r", " ").replace("\n", " ").replace("\"", "\"\"");
        return "\"" + s + "\"";
    }

    private String writeJson(List<String> values) {
        try {
            return om.writeValueAsString(values == null ? List.of() : values);
        } catch (Exception e) {
            return "[]";
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> readJsonList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            return om.readValue(raw, List.class);
        } catch (Exception e) {
            return List.of();
        }
    }
}
