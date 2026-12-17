package com.pcmvp.policy.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.structure.semantic.PredicateBinding;
import com.pcmvp.policy.structure.semantic.SemanticLexicon;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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

    private static final String SCOPE = "SCOPE";
    private static final String NARRATIVE = "NARRATIVE";

    /** 引用其他条款的兜底模式：词表（semantic-roles.yml clauseReference）未配置或注册器缺失时使用。 */
    private static final Pattern DEFAULT_REFERENCE_PATTERN =
            Pattern.compile("[本该原此]{0,2}[指引办法细则规章]{0,3}第[一二三四五六七八九十百零〇两\\d０-９]+条");

    /** 原合同基线字段建议：原文量词关键词 → 缺失的基线字段名。 */
    private static final Map<String, String> BASELINE_FIELD_HINTS = new LinkedHashMap<>();

    static {
        BASELINE_FIELD_HINTS.put("面积", "original_lease_area_sqm");
        BASELINE_FIELD_HINTS.put("期限", "original_lease_term_months");
        BASELINE_FIELD_HINTS.put("租期", "original_lease_term_months");
        BASELINE_FIELD_HINTS.put("租金", "original_monthly_rent");
        BASELINE_FIELD_HINTS.put("底价", "original_base_rent");
    }

    /** 原合同/原出租期限等基线用语：命中即认为该项是跨文档比较。 */
    private static final String[] ORIGINAL_BASELINE_WORDS = {
            "原租赁合同", "原出租合同", "原合同", "原出租期限", "原租赁期限", "原租期", "原出租面积"
    };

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
        FIELD_HINTS.put("lease_method", List.of("招租", "公开", "非公开", "竞价", "交易平台", "进场", "挂牌"));
        FIELD_HINTS.put("property_status", List.of("查封", "危房", "权属", "纠纷", "共有", "抵押", "危险建筑"));
        FIELD_HINTS.put("funding_source", List.of("财政资金", "融资租入", "资金来源"));
        // platform_type 已退役（字段维度定案 2026-12-14），不再作为缺口提示字段；
        // 「交易平台/进场/挂牌」关键词并入 lease_method 提示。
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
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper om;
    private final SemanticLexiconRegistry lexiconRegistry;
    private final ClauseReferenceResolver referenceResolver;

    public RuleCoverageService(JdbcTemplate jdbc, ObjectMapper om, SemanticLexiconRegistry lexiconRegistry,
                               ClauseReferenceResolver referenceResolver) {
        this.jdbc = jdbc;
        this.om = om;
        this.lexiconRegistry = lexiconRegistry;
        this.referenceResolver = referenceResolver;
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
            if (gapInfo == null && isIntroLike(item)) {
                upsertItem(policyId, clause, item, "NOT_APPLICABLE", "gap", "intro",
                        "列举引导句：引出下面的列举项，本身不构成独立义务，不单独判定", null, null, promptVersion);
                continue;
            }
            if (gapInfo == null) {
                gapInfo = gapFor(disposition, item, clauses);
            } else {
                // 拆解时已经按原文记下缺口，不再用角色把处置改写成核查清单。
                disposition = dispositionForReason(gapInfo.reasonCode());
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

    /**
     * 每个条款项只允许一种去向。只看是否生成规则、角色和原文用语，
     * 不按政策或条号区分：任何政策里同一类条款的处置都相同。
     */
    public String dispositionFor(ClauseItem item, Clause clause, boolean hasRule) {
        if (hasRule) return "RULE";
        String role = item.getRole() == null ? "" : item.getRole();
        if (ClauseItem.DEFINITION.equals(role) || NARRATIVE.equals(role) || "0".equals(item.getItemNo())) {
            return "NOT_APPLICABLE";
        }
        if (isApplicability(item, role)) return "GATE";
        if (ClauseItem.PERMISSION.equals(role)) return "NOT_APPLICABLE";
        if (ClauseItem.PROCEDURE.equals(role)) return "CHECKLIST";
        return "MANUAL";
    }

    /** 拆解阶段已经给出的缺口原因对应的处置。不读角色。 */
    static String dispositionForReason(String reason) {
        if (reason == null) {
            return "MANUAL";
        }
        return switch (reason) {
            case "intro", "definitional", "permission_not_covered", "optional_item",
                    "not_applicable", "parent_item" -> "NOT_APPLICABLE";
            case "procedure", "checklist" -> "CHECKLIST";
            case "gate" -> "GATE";
            default -> "MANUAL";
        };
    }

    /** 适用范围类：角色是范围，或原文带「不适用本办法」「参照本办法执行」等范围用语（scopePhrases）。 */
    private boolean isApplicability(ClauseItem item, String role) {
        if (SCOPE.equals(role)) return true;
        String text = item.getItemText() == null ? "" : item.getItemText();
        List<String> phrases = lexiconRegistry.lexicon().getScopePhrases();
        return phrases != null && containsAny(text, phrases.toArray(new String[0]));
    }

    /** 列举引导句：以冒号结尾且带「以下/下列/包括」等引导用语，本身不是独立义务。 */
    private boolean isIntroLike(ClauseItem item) {
        String text = item == null || item.getItemText() == null ? "" : item.getItemText().trim();
        if (text.isEmpty() || !(text.endsWith("：") || text.endsWith(":"))) {
            return false;
        }
        List<String> phrases = lexiconRegistry.lexicon().getIntroPhrases();
        return phrases != null && containsAny(text, phrases.toArray(new String[0]));
    }

    private GapInfo gapFor(String disposition, ClauseItem item, List<Clause> policyClauses) {
        String no = item == null || item.getItemNo() == null ? "" : item.getItemNo().replaceAll("\\s+", "");
        String role = item == null || item.getRole() == null ? "" : item.getRole();
        if ("NOT_APPLICABLE".equals(disposition)) {
            if ("0".equals(no)) {
                return new GapInfo("parent_item", "父项/条款标题，不单独判定", List.of(), null);
            }
            if (ClauseItem.PERMISSION.equals(role)) {
                return new GapInfo("permission_not_covered",
                        "合法情形/例外项：不能生成命中规则，需由谓词或分支要件覆盖", List.of(), null);
            }
            return new GapInfo("not_applicable", "定义或标题，不生成规则", List.of(), null);
        }
        if ("GATE".equals(disposition)) {
            return new GapInfo("gate", "适用范围判断，先于违规规则执行", List.of(), null);
        }
        if ("CHECKLIST".equals(disposition)) {
            return new GapInfo("checklist", "流程/材料类条款项，转人工核查清单", List.of(), null);
        }
        if (ClauseItem.OPEN_LIST.equals(role)) {
            return new GapInfo("open_list", "开放列举（包括但不限于/其他），无法穷尽，转人工核查", List.of(), null);
        }
        GapInfo byText = classifyByText(item == null ? null : item.getItemText(), policyClauses);
        if (byText != null) {
            return byText;
        }
        return new GapInfo("manual", manualDetail(item == null ? null : item.getItemText()), List.of(), null);
    }

    /**
     * manual 兜底理由按原文生成：先看规范情态词命中，再看公文信号，最后引用原文开头；
     * 固定模板句只留给原文空白的情况。语义词表缺失时降级为引用原文。
     */
    String manualDetail(String text) {
        String t = compact(text);
        if (t.isEmpty()) {
            return "未生成可判定规则，需人工核查";
        }
        List<String> modal = phraseHits(t, modalPhrases());
        if (!modal.isEmpty()) {
            return "未生成规则：原文命中规范用语「" + String.join("」「", modal)
                    + "」，但没有可映射的判定字段，需人工确认可判定条件";
        }
        List<String> meta = phraseHits(t, metaPhrases());
        if (!meta.isEmpty()) {
            return "未生成规则：文件自身说明（命中「" + String.join("」「", meta)
                    + "」），不含规范情态词，不构成可判定条件";
        }
        return "未生成规则：原文「" + preview(t) + "」未含应当/不得/可以等规范情态词，需人工确认可判定条件";
    }

    private List<String> metaPhrases() {
        return lexiconRegistry == null ? List.of() : lexiconRegistry.lexicon().getDocumentMetaPhrases();
    }

    private List<String> modalPhrases() {
        if (lexiconRegistry == null) {
            return List.of();
        }
        SemanticLexicon lexicon = lexiconRegistry.lexicon();
        List<String> all = new ArrayList<>();
        if (lexicon.getViolationPhrases() != null) {
            all.addAll(lexicon.getViolationPhrases());
        }
        if (lexicon.getObligationPhrases() != null) {
            all.addAll(lexicon.getObligationPhrases());
        }
        if (lexicon.getPermissionPhrases() != null) {
            all.addAll(lexicon.getPermissionPhrases());
        }
        return all;
    }

    private static List<String> phraseHits(String compact, List<String> phrases) {
        List<String> out = new ArrayList<>();
        if (phrases == null) {
            return out;
        }
        for (String phrase : phrases) {
            if (phrase != null && !phrase.isEmpty() && compact.contains(phrase) && !out.contains(phrase)) {
                out.add(phrase);
            }
        }
        return out;
    }

    private static String preview(String compact) {
        return compact.length() > 24 ? compact.substring(0, 24) + "…" : compact;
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
        if (containsAny(content, "适用于", "起实施", "负责解释")
                || containsAny(content, lexiconRegistry.lexicon().getDefinitionPhrases().toArray(new String[0]))) {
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

    /**
     * 按原文用语给"未生成"一个可行动的归因：引用其他条款、跨文档基线比较、禁止性内容、缺字段。
     * 只看用语模式，不按政策或条号区分；返回 null 表示没有可识别的模式。
     *
     * <p>引用型归因走引用解析：解析成功的引用不算死胡同（失败原因另有其因），
     * 只有悬空引用（被引条号在本文档中不存在）才保留 missing_reference。
     * 无政策条款上下文时保持旧口径：命中引用模式即归 missing_reference。
     */
    public GapInfo classifyByText(String text) {
        return classifyByText(text, null);
    }

    public GapInfo classifyByText(String text, List<Clause> policyClauses) {
        String t = compact(text);
        if (t.isEmpty()) {
            return null;
        }
        List<String> causes = new ArrayList<>();
        List<String> fields = new ArrayList<>();
        String code = null;
        Matcher m = referencePattern().matcher(t);
        boolean refHit = m.find();
        List<ClauseReferenceResolver.ClauseRefResolution> refs = List.of();
        if (refHit && referenceResolver != null && policyClauses != null) {
            refs = referenceResolver.resolve(text, policyClauses);
        }
        if (refHit && refs.isEmpty()) {
            code = "missing_reference";
            causes.add("引用型约束：要求按照「" + m.group() + "」执行，需解析被引条款并复用其规则组合判定");
        } else if (refHit) {
            List<String> dangling = refs.stream()
                    .filter(r -> r.target() == null)
                    .map(ClauseReferenceResolver.ClauseRefResolution::targetNo)
                    .toList();
            if (!dangling.isEmpty()) {
                code = "missing_reference";
                causes.add("引用型约束：引用目标「" + String.join("」「", dangling)
                        + "」在本文档中不存在（外部引用或体例不一致），需人工确认判定来源");
            }
            // 引用全部可解析：被引条款原文已并入生成上下文，失败原因另有其因，不归 missing_reference
        }
        if (containsAny(t, ORIGINAL_BASELINE_WORDS)) {
            if (code == null) {
                code = "cross_document_compare";
            }
            String hitWord = firstHit(t, ORIGINAL_BASELINE_WORDS);
            List<String> baselines = baselineFields(t);
            fields.addAll(baselines);
            causes.add(baselines.isEmpty()
                    ? "跨文档比较：需以「" + hitWord + "」为基线，当前没有对应基线字段"
                    : "跨文档比较：需以「" + hitWord + "」为基线，缺基线字段 " + String.join("、", baselines)
                    + "（需从原租赁合同附件抽取）");
        }
        if (t.contains("免租")) {
            if (code == null) {
                code = "forbidden_content";
            }
            fields.add("has_rent_free_clause");
            causes.add("禁止性内容约束（合同中不得出现免租约定）：可加内容核查反向条件 must_not_state，或补字段 has_rent_free_clause");
        }
        if (causes.isEmpty()) {
            List<String> hinted = suggestFields(t);
            if (hinted.isEmpty()) {
                return null;
            }
            return new GapInfo("missing_field",
                    "缺少可判定字段 " + String.join("、", hinted) + "，需补字段与抽取器或人工建规则", hinted, null);
        }
        return new GapInfo(code, String.join("；", causes), dedupe(fields), null);
    }

    /** 引用片段识别模式：优先词表配置（semantic-roles.yml clauseReference），缺省回落内置默认。 */
    private Pattern referencePattern() {
        if (lexiconRegistry == null) {
            return DEFAULT_REFERENCE_PATTERN;
        }
        return lexiconRegistry.lexicon().getClauseReference().full();
    }

    private List<String> baselineFields(String text) {        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : BASELINE_FIELD_HINTS.entrySet()) {
            if (text.contains(e.getKey()) && !out.contains(e.getValue())) {
                out.add(e.getValue());
            }
        }
        return out;
    }

    private static String firstHit(String text, String... words) {
        for (String w : words) {
            if (text.contains(w)) return w;
        }
        return "";
    }

    private static List<String> dedupe(List<String> in) {
        return new ArrayList<>(new LinkedHashSet<>(in));
    }

    private static String compact(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }

    private static boolean containsAny(String text, String... words) {
        for (String w : words) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    /**
     * 挂有规则的条款项集合：唯一真值是 rule.item_id（规则任何状态都算挂接）。
     *
     * <p>clause_rule_status 是拆解当次写入的快照，发布/驳回/人工关联/N 管线写出/去重清理
     * 都发生在拆解之后，不会回写快照；因此"是否生成规则"一律在读取时按规则表对账。
     * 口径与 PolicyService.rulesOf 一致：active 条款命中 + D-{policyId}- 编码前缀。
     */
    private Set<Long> itemIdsWithRules(Long policyId) {
        Set<Long> out = new LinkedHashSet<>();
        List<Long> clauseIds = jdbc.queryForList(
                "SELECT id FROM clause WHERE policy_id = ? AND status = 'active'", Long.class, policyId);
        if (!clauseIds.isEmpty()) {
            String ids = clauseIds.stream().map(String::valueOf).collect(Collectors.joining(","));
            out.addAll(jdbc.queryForList(
                    "SELECT DISTINCT item_id FROM rule WHERE item_id IS NOT NULL AND clause_id IN (" + ids + ")",
                    Long.class));
        }
        out.addAll(jdbc.queryForList(
                "SELECT DISTINCT item_id FROM rule WHERE item_id IS NOT NULL AND code LIKE ?",
                Long.class, "D-" + policyId + "-%"));
        return out;
    }

    /** 例外覆盖索引：谓词 code → 派生判定字段 / 引用它的规则列表。 */
    private record ExceptionIndex(Map<String, String> derivedByCode, Map<String, List<String>> refsByCode) {
    }

    /**
     * 例外覆盖对账的真值来源：rule_predicate（例外集合 + 判定字段）与规则 DSL 的引用关系。
     * 规则范围与挂接对账同口径（active 条款命中 + D-{policyId}- 编码前缀），不过滤规则状态。
     */
    private ExceptionIndex exceptionIndex(Long policyId) {
        Map<String, String> derived = new LinkedHashMap<>();
        Map<String, List<String>> refs = new LinkedHashMap<>();
        for (Map<String, Object> p : jdbc.queryForList(
                "SELECT code, derived_field FROM rule_predicate WHERE enabled = true")) {
            String code = String.valueOf(p.get("code"));
            Object field = p.get("derived_field");
            derived.put(code, field == null ? "" : String.valueOf(field));
            refs.put(code, new ArrayList<>());
        }
        if (refs.isEmpty()) {
            return new ExceptionIndex(derived, refs);
        }
        List<Long> clauseIds = jdbc.queryForList(
                "SELECT id FROM clause WHERE policy_id = ? AND status = 'active'", Long.class, policyId);
        List<Map<String, Object>> rules;
        if (clauseIds.isEmpty()) {
            rules = jdbc.queryForList("SELECT code, name, dsl FROM rule WHERE code LIKE ?",
                    "D-" + policyId + "-%");
        } else {
            String ids = clauseIds.stream().map(String::valueOf).collect(Collectors.joining(","));
            rules = jdbc.queryForList("SELECT code, name, dsl FROM rule WHERE clause_id IN (" + ids
                    + ") OR code LIKE ?", "D-" + policyId + "-%");
        }
        for (Map<String, Object> rule : rules) {
            Set<String> fields = dslFields((String) rule.get("dsl"));
            if (fields.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, String> e : derived.entrySet()) {
                if (!e.getValue().isBlank() && fields.contains(e.getValue())) {
                    refs.get(e.getKey()).add(ruleRef((String) rule.get("code"), (String) rule.get("name")));
                }
            }
        }
        return new ExceptionIndex(derived, refs);
    }

    /** 从规则 DSL（条件数组，或带 dsl 字段的对象）收集条件字段名；解析失败按无字段处理。 */
    private Set<String> dslFields(String dsl) {
        if (dsl == null || dsl.isBlank()) {
            return Set.of();
        }
        try {
            JsonNode node = om.readTree(dsl);
            JsonNode arr = node.isArray() ? node : node.path("dsl");
            Set<String> out = new LinkedHashSet<>();
            if (arr.isArray()) {
                for (JsonNode cond : arr) {
                    if (cond.hasNonNull("field")) {
                        out.add(cond.get("field").asText());
                    }
                }
            }
            return out;
        } catch (Exception e) {
            return Set.of();
        }
    }

    private static String ruleRef(String code, String name) {
        String c = code == null || code.isBlank() ? "?" : code;
        return name == null || name.isBlank() ? c : c + "「" + name + "」";
    }

    /**
     * PERMISSION 项的例外覆盖判定：
     * 谓词已落地且有规则引用其判定字段 → permission_covered；
     * 有谓词无引用 / 未绑定判定字段 / 谓词未登记 / 未落入任何例外集合 → permission_not_covered，并写明缺口。
     */
    private GapInfo permissionCoverage(ExceptionIndex idx, String predicateCode, String itemText) {
        String code = predicateCode == null || predicateCode.isBlank() ? bindingMatch(itemText) : predicateCode;
        if (code == null) {
            return new GapInfo("permission_not_covered",
                    "合法情形/例外项：例外条件未落入任何例外集合（例外绑定词表未命中），规则不会引用该例外，需人工确认例外条件",
                    List.of(), null);
        }
        List<String> refs = idx.refsByCode().get(code);
        if (refs != null && !refs.isEmpty()) {
            return new GapInfo("permission_covered",
                    "例外集合 " + code + " 已被规则 " + String.join("、", refs)
                            + " 引用：例外分支并入命中条件判定，合法情形不单独生成规则",
                    List.of(), null);
        }
        if (!idx.derivedByCode().containsKey(code)) {
            return new GapInfo("permission_not_covered",
                    "合法情形/例外项：例外谓词 " + code + " 未登记或未启用，规则无法引用该例外，需人工确认例外条件",
                    List.of(), null);
        }
        String field = idx.derivedByCode().get(code);
        if (field == null || field.isBlank()) {
            return new GapInfo("permission_not_covered",
                    "合法情形/例外项：例外集合 " + code + " 已落地但未绑定判定字段，规则无法引用该例外，需补 derived_field 配置或人工确认",
                    List.of(), null);
        }
        return new GapInfo("permission_not_covered",
                "合法情形/例外项：例外集合 " + code + " 已落地，但尚无规则引用其判定字段 " + field
                        + "，相关违规规则需补充该条件，否则会把合法情形误报为违规",
                List.of(), null);
    }

    /** 旧数据兜底：clause_item 未登记谓词代号时，用与语义分析器同一份 binding 词表按原文匹配。 */
    private String bindingMatch(String itemText) {
        if (lexiconRegistry == null || itemText == null) {
            return null;
        }
        List<PredicateBinding> bindings = lexiconRegistry.lexicon().getPredicateBindings();
        if (bindings == null) {
            return null;
        }
        String compact = compact(itemText);
        for (PredicateBinding binding : bindings) {
            if (binding.getTextContains() != null
                    && compact.contains(compact(binding.getTextContains()))) {
                return binding.getCode();
            }
        }
        return null;
    }

    private static Long rowItemId(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    /** 从 coverage/annotation 行拼出最小条款项，供快照与真值不符时按角色重算处置。 */
    private static ClauseItem asItem(Map<String, Object> row) {
        ClauseItem item = new ClauseItem();
        item.setRole((String) row.get("role"));
        item.setItemNo((String) row.get("item_no"));
        item.setItemText((String) row.get("item_text"));
        return item;
    }

    /** 覆盖率汇总 + 项级明细，供政策详情页"规则/未生成条款项"两个视图使用。 */
    public Map<String, Object> coverage(Long policyId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT s.clause_id, s.clause_no, s.clause_title, s.chapter_path, s.domain, s.clause_type,
                       s.item_id, s.item_no, s.role, s.disposition,
                       s.outcome, s.reason_code, s.reason_detail, s.missing_fields, s.attempted_dsl,
                       s.disposition_note, s.prompt_version, s.decided_by,
                       i.item_text, i.predicate_code,
                       LEFT(COALESCE(c.content, ''), 500) AS content
                FROM clause_rule_status s
                JOIN clause c ON c.id = s.clause_id
                LEFT JOIN clause_item i ON i.id = s.item_id
                WHERE s.policy_id = ?
                ORDER BY c.id, COALESCE(i.seq, 0)
                """, policyId);

        Set<Long> ruleItemIds = itemIdsWithRules(policyId);
        ExceptionIndex exceptionIdx = exceptionIndex(policyId);
        int total = rows.size();
        int generated = 0;
        int definitional = 0;
        int openList = 0;
        int intro = 0;
        Map<String, Integer> byReason = new LinkedHashMap<>();
        Map<String, Integer> byRole = new LinkedHashMap<>();
        Map<String, Integer> byDisposition = new LinkedHashMap<>();
        List<Map<String, Object>> detail = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Long itemId = rowItemId(r.get("item_id"));
            boolean hasRule = itemId != null && ruleItemIds.contains(itemId);
            String outcome = String.valueOf(r.get("outcome"));
            String reason = r.get("reason_code") == null ? null : String.valueOf(r.get("reason_code"));
            String disposition = r.get("disposition") == null ? "UNSUPPORTED" : String.valueOf(r.get("disposition"));
            if (hasRule) {
                // 真值是规则挂接：快照里的处置与"未生成原因"一律让位。
                outcome = "generated";
                disposition = "RULE";
                reason = null;
                r.put("reason_code", null);
                r.put("reason_detail", null);
                r.put("missing_fields", "[]");
                r.put("attempted_dsl", null);
            } else if ("generated".equals(outcome)) {
                // 快照记录了规则但规则表里已不存在：按真值降级为未生成。
                outcome = "gap";
                disposition = dispositionFor(asItem(r), null, false);
            }
            if (!hasRule && ClauseItem.PERMISSION.equals(String.valueOf(r.get("role")))
                    && !"human".equals(String.valueOf(r.get("decided_by")))) {
                // 例外覆盖按读取时真值对账：谓词是否落地、规则 DSL 是否引用其判定字段。
                GapInfo permission = permissionCoverage(exceptionIdx,
                        (String) r.get("predicate_code"), (String) r.get("item_text"));
                if (permission != null) {
                    reason = permission.reasonCode();
                    r.put("reason_code", reason);
                    r.put("reason_detail", permission.detail());
                }
            }
            r.put("outcome", outcome);
            r.put("disposition", disposition);
            if ("generated".equals(outcome)) {
                generated++;
            } else if ("definitional".equals(reason)) {
                definitional++;
            } else if ("open_list".equals(reason)) {
                openList++;
            } else if ("intro".equals(reason)) {
                intro++;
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
        int ruleable = Math.max(0, total - definitional - openList - intro);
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

    /** 预填标注表：每条 item 一行，带建议处置、原因、缺失字段；处置按规则挂接真值对账。 */
    public List<Map<String, Object>> annotationRows(Long policyId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT i.item_id, c.clause_no AS article, i.item_no, i.role, i.item_text, i.predicate_code,
                       COALESCE(s.disposition, 'UNSUPPORTED') AS disposition,
                       s.reason_code, s.reason_detail, s.missing_fields, s.decided_by
                FROM clause_item i
                JOIN clause c ON c.id = i.clause_id
                LEFT JOIN clause_rule_status s ON s.item_id = i.id
                WHERE i.policy_id = ?
                ORDER BY i.clause_id, i.seq
                """, policyId);
        Set<Long> ruleItemIds = itemIdsWithRules(policyId);
        ExceptionIndex exceptionIdx = exceptionIndex(policyId);
        for (Map<String, Object> r : rows) {
            Long itemId = rowItemId(r.get("item_id"));
            if (itemId != null && ruleItemIds.contains(itemId)) {
                r.put("disposition", "RULE");
                r.put("reason_code", null);
                r.put("reason_detail", null);
                r.put("missing_fields", null);
            } else if (ClauseItem.PERMISSION.equals(String.valueOf(r.get("role")))
                    && !"human".equals(String.valueOf(r.get("decided_by")))) {
                GapInfo permission = permissionCoverage(exceptionIdx,
                        (String) r.get("predicate_code"), (String) r.get("item_text"));
                if (permission != null) {
                    r.put("reason_code", permission.reasonCode());
                    r.put("reason_detail", permission.detail());
                }
            }
        }
        return rows;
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
