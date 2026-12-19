package com.pcmvp.review.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.AuditVerdict;
import com.pcmvp.audit.review.DecisionViewAssembler;
import com.pcmvp.audit.review.NonpublicLawfulness;
import com.pcmvp.audit.review.PredicateDerivedEvaluator;
import com.pcmvp.audit.review.ReviewScope;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.BizDocumentFile;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.domain.ReviewRecord;
import com.pcmvp.review.mapper.BizDocumentMapper;
import com.pcmvp.review.mapper.ReviewRecordMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.MaterialChecklistItem;
import com.pcmvp.rule.model.SegmentException;
import com.pcmvp.rule.service.DroolsEvalService;
import com.pcmvp.rule.service.EntryGateService;
import com.pcmvp.rule.service.MaterialChecklistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 业务单据审核：本体库对齐字段，规则集判定，知识库在判定后组织理由。
 * 资产租赁用已保存表单和合同附件作为事实，表单覆盖附件抽取。
 */
@Service
public class DocumentAuditService {

    private static final Logger log = LoggerFactory.getLogger(DocumentAuditService.class);

    private final BizDocumentMapper documents;
    private final ReviewRecordMapper records;
    private final ReviewScenarioService scenarios;
    private final DocumentCatalogService catalog;
    private final DroolsEvalService rules;
    private final AuditEngine engine;
    private final JdbcTemplate jdbc;
    private final DocumentReviewService reviews;
    private final AttachmentExtractionService attachments;
    private final DecisionViewAssembler decisionView;
    private final PredicateDerivedEvaluator predicateDerived;
    private final EntryGateService entryGate;
    private final MaterialChecklistService checklist;
    private final ObjectMapper om = new ObjectMapper();

    /** 交易方式六值枚举（与 lease_method 独立维度）。 */
    private static final Set<String> LEASE_TRADE_METHODS = Set.of(
            "OPEN_BIDDING", "AUCTION", "COMPETITIVE_NEGOTIATION",
            "SINGLE_SOURCE_NEGOTIATION", "DIRECT_AGREEMENT", "OTHER");

    /** 例外证明事实的白名单取值：COMPLETE / MISSING。 */
    private static final Set<String> EXCEPTION_SUPPORT_VALUES = Set.of("COMPLETE", "MISSING");

    /** 未选择交易方式时的显式事实值：使以交易方式为前提的规则判为不成立，而非关键事实缺失。 */
    private static final String TRADE_METHOD_UNSPECIFIED = "UNSPECIFIED";

    public DocumentAuditService(BizDocumentMapper documents, ReviewRecordMapper records,
                                ReviewScenarioService scenarios, DocumentCatalogService catalog,
                                DroolsEvalService rules, AuditEngine engine, JdbcTemplate jdbc,
                                DocumentReviewService reviews, AttachmentExtractionService attachments,
                                DecisionViewAssembler decisionView,
                                PredicateDerivedEvaluator predicateDerived,
                                EntryGateService entryGate,
                                MaterialChecklistService checklist) {
        this.documents = documents;
        this.records = records;
        this.scenarios = scenarios;
        this.catalog = catalog;
        this.rules = rules;
        this.engine = engine;
        this.jdbc = jdbc;
        this.reviews = reviews;
        this.attachments = attachments;
        this.decisionView = decisionView;
        this.predicateDerived = predicateDerived;
        this.entryGate = entryGate;
        this.checklist = checklist;
    }

    @Transactional
    public List<Map<String, Object>> audit(long documentId) {
        return audit(documentId, step -> { });
    }

    /** progress 在每一步开始和完成时回调，供页面边审核边展示。判定规则与无进度的审核相同。 */
    @Transactional
    public List<Map<String, Object>> audit(long documentId, Consumer<Map<String, Object>> progress) {
        Consumer<Map<String, Object>> tell = progress == null ? step -> { } : progress;
        tellStep(tell, "doc", "读取单据", "run", null);
        BizDocument doc = documents.selectById(documentId);
        if (doc == null) {
            throw new IllegalArgumentException("单据不存在");
        }
        tellStep(tell, "doc", "读取单据", "done", doc.getName());
        String business = businessOf(doc);
        String leaseSegment = leaseSegmentOf(doc, business);
        // 入口准入：事实抽取/LLM/写审核记录之前校验；不通过不产生记录、不调用 LLM
        if (LeaseSegment.isLease(business)) {
            checkEntryGate(doc);
        }
        String text = doc.getReviewText() == null ? "" : doc.getReviewText();
        tellStep(tell, "scene", "匹配审核场景", "run", null);
        List<Map<String, Object>> matched = scenarios.matching(doc.getLibraryId(), leaseSegment);
        List<Map<String, Object>> out = new ArrayList<>();
        if (business == null) {
            tellStep(tell, "scene", "匹配审核场景", "done", "单据没有业务类型");
            tellStep(tell, "judge", "对照已发布规则判定", "done", "无法审核");
            tellStep(tell, "save", "写入审核记录", "run", null);
            out.add(save(doc, null, "单据没有业务类型，无法审核", "UNCONFIGURED", List.of(), List.of()));
            tellStep(tell, "save", "写入审核记录", "done", "已写入审核记录");
            return out;
        }
        if (matched.isEmpty()) {
            tellStep(tell, "scene", "匹配审核场景", "done", "没有审核场景勾选了这张单据");
            throw new IllegalArgumentException("没有审核场景勾选了这张单据所在的单据库，这次不审核");
        }
        String names = matched.stream().map(item -> String.valueOf(item.get("name"))).reduce((a, b) -> a + "、" + b).orElse("");
        tellStep(tell, "scene", "匹配审核场景", "done", names);
        for (Map<String, Object> scenario : matched) {
            ReviewScope scope = new ReviewScope(business, String.valueOf(scenario.get("name")),
                    longs(scenario.get("ruleSetIds")), new LinkedHashSet<>(longs(scenario.get("libraryIds"))));
            List<String> coverage = coverage(longs(scenario.get("ontologyLibraryIds")), business, scope, leaseSegment);
            out.add(one(doc, text, business, scope, String.valueOf(scenario.get("name")), coverage, tell, leaseSegment));
        }
        return out;
    }

    private void tellStep(Consumer<Map<String, Object>> progress, String key, String label, String state, String detail) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("key", key);
        event.put("label", label);
        event.put("state", state);
        if (detail != null && !detail.isBlank()) event.put("detail", detail);
        progress.accept(event);
    }

    private Map<String, Object> one(BizDocument doc, String text, String business, ReviewScope scope,
                                    String scenarioName, List<String> coverage,
                                    Consumer<Map<String, Object>> progress, String leaseSegment) {
        List<Long> setIds = scope.usesRuleSets() ? scope.ruleSetIds() : null;
        // 文档影子审查没有申报材料核对行上下文（declaration_material 行只在申报单域存在），
        // 材料判定规则在此不适用，跳过以免 fail-closed 全量误报；其 material:* 派生键也不进抽取字段清单。
        List<Rule> selected = rules.selectRules(business, setIds, leaseSegment).stream()
                .filter(r -> !rules.isMaterialRule(r))
                .toList();
        Set<String> fields = new LinkedHashSet<>();
        for (Rule rule : selected) {
            fields.addAll(rules.missingFields(rule, Map.of()));
        }
        boolean lease = "lease".equals(business);
        String factsLabel = lease ? "读取表单和合同附件" : "从审核文本抽取字段";
        tellStep(progress, "facts", factsLabel, "run", null);
        Map<String, Object> fact = extract(text, fields);
        boolean formIncluded = false;
        boolean attachmentIncluded = false;
        Map<String, String> contractEvidence = Map.of();
        if (lease) {
            AttachmentExtractionService.Result extracted = attachmentFacts(doc, leaseSegment);
            extracted.facts().forEach(fact::putIfAbsent);
            fact.putAll(AttachmentExtractionService.materialFacts(extracted));
            contractEvidence = extracted.evidence() == null ? Map.of() : extracted.evidence();
            attachmentIncluded = extracted.documents() != null && !extracted.documents().isEmpty();
            formIncluded = mergeLeaseForm(doc, fact);
        }
        derive(fact);
        String factsDetail = lease
                ? (formIncluded && attachmentIncluded ? "已读取表单和合同附件"
                : formIncluded ? "已读取已保存表单"
                : attachmentIncluded ? "已读取合同附件" : "没有可读取的表单和附件")
                : "已从审核文本抽取字段";
        tellStep(progress, "facts", factsLabel, "done", factsDetail);
        tellStep(progress, "judge", "对照已发布规则判定", "run", scenarioName);
        AuditVerdict verdict = engine.judgeText(business, fact, scope, coverage, leaseSegment);
        List<Map<String, Object>> hits = readHits(verdict.hitsJson());
        String result = groundResult(verdict.result(), hits);
        String summary = "UNCONFIGURED".equals(result)
                ? scenarioName + "：规则集还没有已发布的可执行规则"
                : scenarioName + "：" + label(result);
        tellStep(progress, "judge", "对照已发布规则判定", "done", label(result));
        tellStep(progress, "save", "写入审核记录", "run", null);
        Map<String, Object> dv = null;
        String dvJson = null;
        if (lease) {
            dv = decisionView.assemble(fact, verdict, verdict.hits(), leaseSegment, contractEvidence);
            try {
                dvJson = om.writeValueAsString(dv);
            } catch (Exception e) {
                dvJson = null;
            }
        }
        Map<String, Object> saved = save(doc, scenarioName, summary, result, hits, verdict.coverage(),
                formIncluded || attachmentIncluded, dvJson);
        if (dv != null) {
            saved.put("decisionView", dv);
        }
        tellStep(progress, "save", "写入审核记录", "done", "已写入审核记录");
        return saved;
    }

    /** 已保存的租赁表单覆盖附件抽取。金额写着 XX 这类占位时不当成数值。包级可见以便单测派生逻辑。 */
    boolean mergeLeaseForm(BizDocument doc, Map<String, Object> fact) {
        if (doc.getFormJson() == null || doc.getFormJson().isBlank()) return false;
        Map<String, Object> form;
        try {
            form = om.readValue(doc.getFormJson(), new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return false;
        }
        LocalDate start = parseDate(form.get("leaseStart"));
        LocalDate end = parseDate(form.get("leaseEnd"));
        if (end != null) fact.put("contract_end_date", end.toString());
        if (start != null && end != null && !end.isBefore(start)) {
            fact.put("lease_term_months", (double) ChronoUnit.MONTHS.between(start, end.plusDays(1)));
        }
        Double area = number(form.get("leaseArea"));
        if (area != null) fact.put("lease_area_sqm", area);
        Double deposit = number(form.get("deposit"));
        if (deposit != null) fact.put("deposit_amount", deposit);
        String funding = mapFundingSource(text(form.get("ownership")));
        if (funding != null) fact.put("funding_source", funding);
        String purpose = text(form.get("purpose"));
        String use = mapPropertyUse(purpose);
        if (use == null && purpose.contains("住")) use = "RESIDENTIAL";
        if (use != null) fact.put("property_use", use);
        String tradeMethod = text(form.get("leaseTradeMethod"));
        if (LEASE_TRADE_METHODS.contains(tradeMethod)) {
            fact.put("lease_trade_method", tradeMethod);
        } else if (text(fact.get("lease_trade_method")).isEmpty()) {
            // 表单未选择交易方式且附件也未抽到具体方式：记为未选择，交易方式条件规则不适用
            fact.put("lease_trade_method", TRADE_METHOD_UNSPECIFIED);
        }
        String subleaseSupport = text(form.get("subleaseSupport"));
        if (EXCEPTION_SUPPORT_VALUES.contains(subleaseSupport)) {
            fact.put("sublease_support", subleaseSupport);
        }
        // 显式 isRenewal 优先；历史单据无该字段时保留 signType 文本映射作为兼容回退（仅租赁表单映射）
        Boolean renewal = explicitBool(form.get("isRenewal"));
        if (renewal == null) {
            String sign = text(form.get("signType"));
            if (sign.contains("续")) renewal = true;
            else if (sign.contains("新")) renewal = false;
        }
        if (renewal != null) fact.put("is_renewal", renewal);
        // 新增租赁事实仅在非空时写入，保留附件抽取结果，不覆盖成默认 false/null
        Double originalArea = number(form.get("originalLeaseAreaSqm"));
        if (originalArea != null) fact.put("original_lease_area_sqm", originalArea);
        Double originalTerm = number(form.get("originalLeaseTermMonths"));
        if (originalTerm != null) fact.put("original_lease_term_months", originalTerm);
        Boolean rentFree = explicitBool(form.get("hasRentFreeClause"));
        if (rentFree != null) fact.put("has_rent_free_clause", rentFree);
        String assessment = text(form.get("thirdPartyAssessmentStatus"));
        if (!assessment.isBlank()) fact.put("third_party_assessment_status", assessment);
        String exchange = text(form.get("onExchange"));
        if (exchange.contains("否") || exchange.contains("未达到")) {
            fact.put("platform_type", "NONE");
            // 未上公共资源交易平台即未公开招租；二次流拍后自行组织招租的合法情形
            // 由 nonpublic_lawfulness 后续扩展承载（当前未建，见 R1–R6 枚举）
            fact.put("lease_method", "NON_PUBLIC");
        } else {
            String platform = mapPlatform(exchange);
            if (platform != null) fact.put("platform_type", platform);
            // 字段维度定案（2026-12-14）：进场合一维度由 lease_method 承载。表单「是否上交易平台」
            // 选「是」即经公共资源交易平台公开招租 ⇒ PUBLIC，与 否/未达到 ⇒ NON_PUBLIC 派生互为镜像；
            // THIRD_PARTY 只是平台属性修饰、推不出程序公开性，NONE 保持现状不派生。
            if (exchange.contains("是") || "SZ_PUBLIC".equals(platform)) {
                fact.put("lease_method", "PUBLIC");
            }
        }
        // 当事人进 fact：只供企业制度在场匹配用，不进任何规则 DSL
        List<String> partyNames = new ArrayList<>();
        List<String> partyRoles = new ArrayList<>();
        collectParty(form, "partiesA", "LESSOR", partyNames, partyRoles);
        collectParty(form, "partiesB", "LESSEE", partyNames, partyRoles);
        collectParty(form, "partiesC", "THIRD", partyNames, partyRoles);
        if (!partyNames.isEmpty()) {
            fact.put("party_names", partyNames);
            fact.put("party_roles", partyRoles);
        }
        // 政策适用维度：表单填了就进事实，没填留空（政策适用判定会给出未判定原因）
        putIfPresent(fact, "subject_type", form.get("subjectType"));
        putIfPresent(fact, "jurisdiction", form.get("jurisdiction"));
        putIfPresent(fact, "property_scope", form.get("propertyScope"));
        return true;
    }

    /** 表单显式布尔值解析（true/false/是/否/已约定/没有约定等明确二值）；无法判定返回 null。 */
    private static Boolean explicitBool(Object value) {
        if (value instanceof Boolean b) return b;
        if (value == null) return null;
        String raw = String.valueOf(value).trim();
        if (raw.isEmpty()) return null;
        if (raw.equalsIgnoreCase("true") || raw.equals("是") || raw.equals("续租") || raw.equals("续签")) return true;
        if (raw.equalsIgnoreCase("false") || raw.equals("否") || raw.equals("新签")) return false;
        return null;
    }

    /** 入口门禁：从已保存表单映射 is_renewal 上下文 + 已上传附件槽位集合，按域配置校验。 */
    private void checkEntryGate(BizDocument doc) {
        Map<String, Object> context = new LinkedHashMap<>();
        Map<String, Object> form = readForm(doc.getFormJson());
        if (form != null) {
            Boolean renewal = explicitBool(form.get("isRenewal"));
            if (renewal == null) {
                String sign = text(form.get("signType"));
                if (sign.contains("续")) renewal = true;
                else if (sign.contains("新")) renewal = false;
            }
            if (renewal != null) context.put("is_renewal", renewal);
        }
        Set<String> slots = new LinkedHashSet<>();
        if (reviews != null) {
            for (BizDocumentFile file : reviews.filesOf(doc.getId())) {
                if (file.getSlot() != null && !file.getSlot().isBlank()) {
                    slots.add(file.getSlot().trim());
                }
            }
        }
        List<String> violations = entryGate == null ? List.of() : entryGate.check("lease", context, slots);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", violations));
        }
    }

    private Map<String, Object> readForm(String formJson) {
        if (formJson == null || formJson.isBlank()) return null;
        try {
            return om.readValue(formJson, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    private static void putIfPresent(Map<String, Object> fact, String key, Object value) {
        String text = text(value);
        if (!text.isBlank()) {
            fact.put(key, text);
        }
    }

    /** 从表单当事人名单取 name，跳过空值；roles 与 names 平行。 */
    private static void collectParty(Map<String, Object> form, String key, String role,
                                     List<String> names, List<String> roles) {
        Object value = form.get(key);
        if (!(value instanceof List<?> list)) return;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> row)) continue;
            String name = text(row.get("name"));
            if (name.isBlank()) continue;
            names.add(name);
            roles.add(role);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static Double number(Object value) {
        if (value instanceof Number number) return number.doubleValue();
        String raw = text(value).replace(",", "");
        if (!raw.matches("-?\\d+(\\.\\d+)?")) return null;
        return Double.valueOf(raw);
    }

    private static LocalDate parseDate(Object value) {
        String raw = text(value);
        if (raw.length() < 10) return null;
        try {
            return LocalDate.parse(raw.substring(0, 10));
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> save(BizDocument doc, String scenarioName, String summary, String result,
                                     List<Map<String, Object>> hits, List<String> coverage) {
        return save(doc, scenarioName, summary, result, hits, coverage, false, null);
    }

    private Map<String, Object> save(BizDocument doc, String scenarioName, String summary, String result,
                                     List<Map<String, Object>> hits, List<String> coverage, boolean filesIncluded,
                                     String decisionViewJson) {
        ReviewRecord row = new ReviewRecord();
        row.setDocumentId(doc.getId());
        row.setReviewType("document");
        row.setResult(result);
        row.setSummary(trim(summary + detail(hits, coverage), 1000));
        row.setSourceRef("document:" + doc.getId() + ":" + System.nanoTime());
        row.setDecisionView(decisionViewJson);
        row.setCreatedAt(LocalDateTime.now());
        records.insert(row);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("scenarioName", scenarioName);
        view.put("result", result);
        view.put("hits", hits);
        view.put("coverage", coverage);
        view.put("filesIncluded", filesIncluded);
        view.put("recordId", row.getId());
        return view;
    }

    private List<String> coverage(List<Long> ontologyIds, String business, ReviewScope scope, String leaseSegment) {
        if (ontologyIds.isEmpty()) return List.of();
        String marks = String.join(",", ontologyIds.stream().map(id -> "?").toList());
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT o.description, cp.bind_fields AS fields FROM ontology_placement op "
                        + "JOIN obligation o ON o.id = op.obligation_id "
                        + "LEFT JOIN control_point cp ON cp.obligation_id = o.id "
                        + "WHERE op.library_id IN (" + marks + ")",
                ontologyIds.toArray());
        List<Long> setIds = scope.usesRuleSets() ? scope.ruleSetIds() : null;
        Set<String> ruleFields = new LinkedHashSet<>();
        for (Rule rule : rules.selectRules(business, setIds, leaseSegment)) {
            ruleFields.addAll(rules.missingFields(rule, Map.of()));
        }
        List<String> notes = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String fields = row.get("fields") == null ? "" : row.get("fields").toString().trim();
            if (fields.isEmpty() || row.get("description") == null) continue;
            boolean covered = false;
            for (String field : fields.split("[,、]")) {
                if (ruleFields.contains(field.trim())) covered = true;
            }
            if (!covered) {
                notes.add("该义务尚未形成可执行规则：" + row.get("description"));
            }
        }
        return notes;
    }

    private Map<String, Object> extract(String text, Set<String> fields) {
        Map<String, Object> fact = new LinkedHashMap<>();
        Set<String> wanted = new LinkedHashSet<>(fields);
        if (wanted.contains("days_since_assessment")) wanted.add("assessment_date");
        if (wanted.contains("deal_discount")) {
            wanted.add("deal_price");
            wanted.add("listing_price");
        }
        if (wanted.contains("nonpublic_lawfulness")) {
            wanted.add("lease_method");
            wanted.add("nonpublic_reason");
            wanted.add("nonpublic_support");
            wanted.add("lease_term_months");
            wanted.add("city_approval_no");
        }
        if (wanted.contains("single_source_lawfulness")) {
            wanted.add("lease_trade_method");
            wanted.add("bidder_count");
        }
        if (wanted.contains("direct_agreement_lawfulness")) {
            wanted.add("lease_trade_method");
            wanted.add("bidder_count");
        }
        if (wanted.contains("days_to_expiry")) {
            wanted.add("contract_end_date");
        }
        for (String field : wanted) {
            Object value = pull(text, field);
            if (value != null) fact.put(field, value);
        }
        return fact;
    }

    /** 包级可见以便单测验证确定性派生与覆盖行为。 */
    void derive(Map<String, Object> fact) {
        if (fact.get("assessment_date") instanceof String date && !date.isBlank()) {
            fact.put("days_since_assessment", ChronoUnit.DAYS.between(LocalDate.parse(date), LocalDate.now()));
        }
        if (fact.get("deal_price") instanceof Number deal && fact.get("listing_price") instanceof Number listing
                && listing.doubleValue() > 0) {
            fact.put("deal_discount", deal.doubleValue() / listing.doubleValue());
        }
        if (fact.get("nonpublic_lawfulness") == null) {
            String lawfulness = NonpublicLawfulness.evaluate(
                    str(fact.get("lease_method")),
                    str(fact.get("nonpublic_reason")),
                    fact.get("lease_term_months") instanceof Number n ? n.intValue() : null,
                    str(fact.get("nonpublic_support")),
                    str(fact.get("city_approval_no")));
            if (lawfulness != null) fact.put("nonpublic_lawfulness", lawfulness);
        }
        if (fact.get("days_to_expiry") == null && fact.get("contract_end_date") instanceof String date
                && !date.isBlank()) {
            fact.put("days_to_expiry", (double) ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.parse(date)));
        }
        // 合同常只写月租金，规则按年租金门槛判定：缺失年租金时由月租金确定性换算（万元/月 × 12 = 万元/年）
        if (fact.get("annual_rent") == null && fact.get("monthly_rent") instanceof Number monthly) {
            fact.put("annual_rent", monthly.doubleValue() * 12);
        }
        if (predicateDerived != null) {
            // 强制覆盖派生字段，避免附件 LLM 或文本抽取结果绕过确定性求值
            predicateDerived.evaluate(fact);
        }
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private Object pull(String text, String field) {
        return switch (field) {
            case "disposal_mode" -> textAfter(text, "处置方式");
            case "pricing_mode" -> textAfter(text, "定价方式", "计价方式");
            case "book_value" -> numberAfter(text, "账面价值");
            case "appraised_value" -> numberAfter(text, "评估值");
            case "listing_price" -> numberAfter(text, "挂牌价", "拟挂牌价");
            case "deal_price" -> numberAfter(text, "成交价");
            case "balance_ratio" -> ratioAfter(text, "余额占净资产", "担保余额");
            case "guarantee_amount" -> numberAfter(text, "担保金额");
            case "lease_term_months" -> numberAfter(text, "租期");
            case "extension_months" -> numberAfter(text, "延续期限", "顺延期限");
            case "lease_method" -> LeaseMethodTextParser.extractLeaseMethod(text);
            case "lease_trade_method" -> LeaseMethodTextParser.extractTradeMethod(text);
            case "sublease_support" -> support(textAfter(text, "转租分租例外证明", "转租、分租例外证明", "同意转租证明材料"));
            case "nonpublic_reason" -> mapReason(textAfter(text, "非公开理由", "非公开情形", "出租理由"));
            case "nonpublic_support" -> support(textAfter(text, "证明材料", "说明材料", "证明文件"));
            case "entity_type" -> mapEntityType(textAfter(text, "单位性质", "主体类型", "单位类型"));
            case "appraised_rent" -> numberAfter(text, "评估价", "评估租金");
            case "lease_area_sqm" -> numberAfter(text, "建筑面积", "面积");
            case "annual_rent" -> numberAfter(text, "年租金");
            case "rent_adjust_clause" -> flag(text, "调整租金", "未约定", "约定", "调租");
            case "sublease_clause" -> flag(text, "转租", "未约定", "不得转租", "不得");
            case "supervisor_approval_no" -> blank(textAfter(text, "主管部门批复", "批复文号", "审批文号"));
            case "fiscal_filing_no" -> blank(textAfter(text, "财政备案号", "备案号", "备案文号"));
            case "investor_approval_no" -> blank(textAfter(text, "出资单位审批", "管理人审批"));
            case "city_approval_no" -> blank(textAfter(text, "市政府同意", "区政府同意", "政府同意"));
            case "property_status" -> mapPropertyStatus(textAfter(text, "物业状态", "房屋状态", "权属状态"));
            case "funding_source" -> mapFundingSource(textAfter(text, "资金来源", "取得方式"));
            case "coowner_consent" -> flag(text, "共有人", "不同意", "同意", "同意");
            case "property_use" -> mapPropertyUse(textAfter(text, "物业用途", "房屋用途"));
            case "platform_type" -> mapPlatform(textAfter(text, "交易平台", "招租平台", "进场方式"));
            case "trade_record_no" -> blank(textAfter(text, "交易编号", "挂牌编号"));
            case "bid_base_type" -> mapBidBase(textAfter(text, "底价依据", "定价依据"));
            case "appraisal_filing_no" -> blank(textAfter(text, "评估备案号", "评估报告备案"));
            case "plan_filing_no" -> blank(textAfter(text, "方案备案号", "出租方案备案"));
            case "bidder_count" -> numberAfter(text, "报名人数", "意向承租方数量", "意向承租人数", "符合条件的意向承租人数量");
            case "public_notice_days" -> numberAfter(text, "公示天数", "公示");
            case "original_base_rent" -> numberAfter(text, "原招租底价", "原底价");
            case "price_cut_ratio" -> ratioAfter(text, "降价幅度", "下调幅度");
            case "cumulative_price_cut" -> ratioAfter(text, "累计降价");
            case "price_below_explanation" -> flag(text, "书面说明", "无", "有", "说明");
            case "decision_meeting" -> mapDecisionMeeting(textAfter(text, "研究决策", "会议"));
            case "sublease_occurred" -> flag(text, "转租", "未转租", "转租", "已转租");
            case "public_welfare_terms" -> flag(text, "公益考核", "无", "有", "考核");
            case "annual_filing_no" -> blank(textAfter(text, "年度备案号", "年度备案"));
            case "change_type" -> mapChangeType(textAfter(text, "变更类型", "变更内容"));
            case "reapproval_no" -> blank(textAfter(text, "变更批复", "重新审批"));
            case "contract_end_date" -> dateAfter(text, "到期日");
            case "internal_decision_no" -> blank(textAfter(text, "内部决策", "会议纪要"));
            case "special_case_note" -> flag(text, "特殊情况", "无", "有", "说明");
            case "force_majeure_clause" -> flag(text, "不可抗力", "无", "有", "终止");
            case "approval_date" -> dateAfter(text, "批复日期");
            case "contract_signed_date" -> dateAfter(text, "签订日期");
            case "upload_date" -> dateAfter(text, "上传日期");
            case "contract_type" -> mapContractType(textAfter(text, "合同类型", "行为类型"));
            case "property_type" -> mapPropertyType(textAfter(text, "物业类型", "房屋类型"));
            case "tenant_type" -> mapTenantType(textAfter(text, "承租人类型", "承租对象"));
            case "is_supporting_commercial" -> flag(text, "配建商业", "无", "有", "配套");
            case "welfare_assessment_result" -> mapWelfareResult(textAfter(text, "考核结果"));
            case "monthly_rent" -> numberAfter(text, "租金");
            case "market_rent_ref" -> numberAfter(text, "市场参考租金", "市场参考");
            case "deposit_amount" -> numberAfter(text, "押金", "履约保证金", "保证金");
            case "rent_arrears" -> numberAfter(text, "拖欠租金", "欠租", "租金欠缴");
            case "guaranteeee_rating" -> textAfter(text, "评级", "被担保方评级");
            case "resolution_no" -> blank(textAfter(text, "决议编号", "决议文号", "决策决议编号"));
            case "assessment_date" -> dateAfter(text, "评估基准日");
            case "exemption" -> flag(text, "豁免", "无", "否", "符合");
            case "is_holding_sub" -> flag(text, "控股子企业", "否", "是", "是");
            case "counter_guarantee" -> flag(text, "反担保", "未落实", "已落实", "已落实");
            case "is_renewal" -> flag(text, "续签", "否", "是", "是");
            default -> null;
        };
    }

    /** 附件事实：只在有上传附件时触发；附件缺失不影响纯文本审核。 */
    private AttachmentExtractionService.Result attachmentFacts(BizDocument doc, String leaseSegment) {
        try {
            List<BizDocumentFile> files = reviews.filesOf(doc.getId());
            if (files.isEmpty()) return AttachmentExtractionService.EMPTY;
            List<AttachmentExtractionService.Source> sources = new ArrayList<>();
            for (BizDocumentFile file : files) {
                byte[] bytes = reviews.bytesOf(file);
                if (bytes != null && bytes.length > 0) {
                    sources.add(new AttachmentExtractionService.Source(file.getFileName(), bytes, file.getSlot()));
                }
            }
            if (sources.isEmpty()) return AttachmentExtractionService.EMPTY;
            // 按本条线材料核对模板核对已上传附件，材料/内容状态转为 material:* 事实供材料规则判定
            List<MaterialChecklistItem> template = checklist == null
                    ? List.of() : checklist.materialChecklist("lease", false, leaseSegment);
            return attachments.extract(sources, template);
        } catch (Exception e) {
            log.warn("attachment fact extraction failed documentId={}", doc.getId(), e);
            return AttachmentExtractionService.EMPTY;
        }
    }

    private String businessOf(BizDocument doc) {
        if (doc.getScenario() != null && !doc.getScenario().isBlank()) return doc.getScenario();
        if (doc.getLibraryId() == null) return null;
        DocumentLibrary library = catalog.requireLibrary(doc.getLibraryId());
        return library.getScenario();
    }

    /** 租赁单据的条线取自所属单据库；单据库没标条线就不能审核，避免整条线规则混跑。 */
    private String leaseSegmentOf(BizDocument doc, String business) {
        if (!LeaseSegment.isLease(business)) {
            return null;
        }
        DocumentLibrary library = doc.getLibraryId() == null ? null : catalog.requireLibrary(doc.getLibraryId());
        String segment = library == null ? null : library.getLeaseSegment();
        if (segment == null || segment.isBlank()) {
            throw SegmentException.required("租赁单据所在单据库没有租赁条线，无法确定按哪条线审核");
        }
        return segment;
    }

    private static String textAfter(String text, String... labels) {
        for (String label : labels) {
            Matcher matcher = Pattern.compile(label + "\\s*[:：]\\s*([^；;\\n]+)").matcher(text);
            if (matcher.find()) return matcher.group(1).trim();
        }
        return null;
    }

    private static Double numberAfter(String text, String... labels) {
        String raw = textAfter(text, labels);
        if (raw == null) return null;
        Matcher matcher = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(raw.replace(",", ""));
        if (!matcher.find()) return null;
        return Double.valueOf(matcher.group(1));
    }

    private static Double ratioAfter(String text, String... labels) {
        String raw = textAfter(text, labels);
        if (raw == null) return null;
        Matcher percent = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*%").matcher(raw);
        if (percent.find()) return Double.valueOf(percent.group(1)) / 100d;
        Matcher number = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(raw);
        return number.find() ? Double.valueOf(number.group(1)) : null;
    }

    private static String dateAfter(String text, String label) {
        String raw = textAfter(text, label);
        if (raw == null) return null;
        Matcher matcher = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})").matcher(raw);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Boolean flag(String text, String label, String noWord, String yesWord, String yesHint) {
        String raw = textAfter(text, label);
        if (raw == null) return null;
        if (raw.contains(noWord)) return false;
        if (raw.contains(yesWord) || raw.contains(yesHint)) return true;
        return null;
    }

    private static String blank(String raw) {
        if (raw == null) return null;
        if (raw.equals("无") || raw.equals("未填") || raw.equals("—") || raw.equals("-")) return "";
        return raw;
    }

    private static String mapReason(String raw) {
        if (raw == null) return null;
        if (raw.contains("公益") || raw.contains("国计民生")) return "R1";
        if (raw.contains("同层级")) return "R2";
        if (raw.contains("下属")) return "R3";
        if (raw.contains("6个月") || raw.contains("六个月")) return "R4";
        if (raw.contains("涉密") || raw.contains("侦查")) return "R5";
        if (raw.contains("政府同意")) return "R6";
        return null;
    }

    private static String mapEntityType(String raw) {
        if (raw == null) return null;
        if (raw.contains("未脱钩")) return "UNHOOKED";
        if (raw.contains("出资") || raw.contains("企业")) return "INST_ENTERPRISE";
        if (raw.contains("行政事业") || raw.contains("机关")) return "GENERAL";
        return null;
    }

    private static String support(String raw) {
        if (raw == null) return null;
        if (raw.contains("齐全") || raw.contains("已提供") || raw.contains("有")) return "COMPLETE";
        if (raw.contains("缺失") || raw.contains("未提供") || raw.contains("无")) return "MISSING";
        return null;
    }

    private static String mapPropertyStatus(String raw) {
        if (raw == null) return null;
        if (raw.contains("查封")) return "SEIZED";
        if (raw.contains("危房") || raw.contains("危险建筑")) return "DANGEROUS";
        if (raw.contains("权属") || raw.contains("纠纷")) return "DISPUTE";
        if (raw.contains("共有人")) return "COOWNER_REFUSED";
        if (raw.contains("办公")) return "OFFICE";
        return null;
    }

    private static String mapFundingSource(String raw) {
        if (raw == null) return null;
        if (raw.contains("融资租入")) return "FINANCE_LEASE";
        if (raw.contains("财政") && raw.contains("租")) return "FISCAL_RENTED";
        if (raw.contains("自有")) return "OWN";
        return null;
    }

    private static String mapPropertyUse(String raw) {
        if (raw == null) return null;
        if (raw.contains("办公")) return "OFFICE";
        if (raw.contains("商业") || raw.contains("商铺")) return "COMMERCIAL";
        if (raw.contains("住宅") || raw.contains("住房")) return "RESIDENTIAL";
        return null;
    }

    private static String mapPlatform(String raw) {
        if (raw == null) return null;
        if (raw.contains("深圳市公共资源交易平台") || raw.contains("深圳公共资源")) return "SZ_PUBLIC";
        if (raw.contains("第三方")) return "THIRD_PARTY";
        if (raw.contains("未") || raw.contains("无")) return "NONE";
        return null;
    }

    private static String mapBidBase(String raw) {
        if (raw == null) return null;
        if (raw.contains("指导价")) return "GUIDE";
        if (raw.contains("评估")) return "APPRAISAL";
        if (raw.contains("上一轮") || raw.contains("原合同")) return "LAST_CONTRACT";
        return null;
    }

    private static String mapDecisionMeeting(String raw) {
        if (raw == null) return null;
        if (raw.contains("党组")) return "PARTY_GROUP";
        if (raw.contains("办公会")) return "OFFICE_MEETING";
        return null;
    }

    private static String mapChangeType(String raw) {
        if (raw == null) return null;
        if (raw.contains("面积")) return "AREA";
        if (raw.contains("价格") || raw.contains("租金")) return "PRICE";
        if (raw.contains("期限") || raw.contains("租期")) return "TERM";
        return null;
    }

    private static String mapContractType(String raw) {
        if (raw == null) return null;
        if (raw.contains("租赁") || raw.contains("出租")) return "LEASE";
        if (raw.contains("出借")) return "LEND";
        if (raw.contains("委托经营")) return "ENTRUST";
        if (raw.contains("承包")) return "CONTRACT";
        if (raw.contains("联营")) return "JOINT";
        return null;
    }

    private static String mapPropertyType(String raw) {
        if (raw == null) return null;
        if (raw.contains("公有住房")) return "PUBLIC_HOUSING";
        if (raw.contains("保障房") || raw.contains("保障性住房")) return "AFFORDABLE";
        if (raw.contains("人才")) return "TALENT_HOUSING";
        if (raw.contains("创新型产业")) return "INNOVATION_INDUSTRY";
        if (raw.contains("厂房")) return "FACTORY";
        if (raw.contains("商业") || raw.contains("商铺")) return "COMMERCIAL";
        return null;
    }

    private static String mapTenantType(String raw) {
        if (raw == null) return null;
        if (raw.contains("职工")) return "STAFF";
        if (raw.contains("个人")) return "QUALIFIED_INDIVIDUAL";
        if (raw.contains("企业")) return "QUALIFIED_ENTERPRISE";
        return null;
    }

    private static String mapWelfareResult(String raw) {
        if (raw == null) return null;
        if (raw.contains("达标") || raw.contains("合格")) return "PASS";
        if (raw.contains("不达标") || raw.contains("不合格")) return "FAIL";
        return null;
    }

    private static String label(String result) {
        return switch (result) {
            case "RED" -> "红";
            case "YELLOW", "UNDETERMINED" -> "黄灯 · 需人工复核";
            case "PASS" -> "绿";
            default -> "未配置可执行规则";
        };
    }

    /**
     * 对外只保留红 / 黄 / 绿。挂接原文的红命中升红；黄命中、缺原文、gap 与历史 UNDETERMINED 归黄灯。
     * 解释使用规则上已有的条款，不在结论之后再检索知识库。
     */
    static String groundResult(String result, List<Map<String, Object>> hits) {
        if ("UNCONFIGURED".equals(result)) return result;
        boolean red = false;
        boolean yellow = false;
        boolean loose = false;
        boolean gap = false;
        for (Map<String, Object> hit : hits) {
            String status = String.valueOf(hit.get("status"));
            if ("gap".equals(status)) {
                gap = true;
                continue;
            }
            if (!"hit".equals(status)) continue;
            if (cited(hit)) {
                String severity = String.valueOf(hit.get("severity"));
                if ("红".equals(severity)) red = true;
                else if ("黄".equals(severity)) yellow = true;
            } else {
                loose = true;
            }
        }
        if (red) return "RED";
        if (yellow) return "YELLOW";
        // 引擎已判 YELLOW（含仅由缺失事实产生的待人工核查/黄灯）：保留黄灯
        if ("YELLOW".equals(result)) return "YELLOW";
        // 未挂接原文的命中、gap 与历史 UNDETERMINED 统一按黄灯（需人工复核）外显，不再出现第四种颜色
        if (loose || gap || "UNDETERMINED".equals(result)) return "YELLOW";
        return "PASS";
    }

    private static boolean cited(Map<String, Object> hit) {
        Object quote = hit.get("quote");
        return quote != null && !String.valueOf(quote).isBlank();
    }

    private static String detail(List<Map<String, Object>> hits, List<String> coverage) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> hit : hits) {
            if (!"hit".equals(hit.get("status"))) continue;
            sb.append(" ").append(hit.get("code")).append(" ").append(hit.get("advice"));
            Object clauseRef = hit.get("clauseRef");
            if (clauseRef != null && !String.valueOf(clauseRef).isBlank()) {
                sb.append(" 依据：").append(clauseRef);
            }
            if (cited(hit)) {
                sb.append(" 原文：").append(hit.get("quote"));
            } else {
                sb.append(" 没有挂接条款原文，按黄灯待人工复核");
            }
        }
        for (Map<String, Object> hit : hits) {
            if ("gap".equals(hit.get("status")) && hit.get("name") != null) {
                sb.append(" 待确认：").append(hit.get("name"));
            }
        }
        for (String note : coverage) sb.append(" ").append(note);
        return sb.toString();
    }

    private List<Map<String, Object>> readHits(String json) {
        try {
            return om.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String trim(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    @SuppressWarnings("unchecked")
    private static List<Long> longs(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<Long> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Number number) out.add(number.longValue());
        }
        return out;
    }
}
