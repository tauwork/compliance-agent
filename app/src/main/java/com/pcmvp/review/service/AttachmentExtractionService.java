package com.pcmvp.review.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.FileTypeDetector;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import com.pcmvp.policy.ingest.parser.DocumentParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 附件事实抽取（C 方案）：把合同、批复、备案、权属证明等附件读成结构化事实。
 *
 * <p>定位是“带证据的预填”，不是“AI 下结论”：
 * <ul>
 *   <li>每个合同条款/材料只输出 FOUND / MISSING / UNKNOWN；</li>
 *   <li>找不到证据一律 UNKNOWN，不猜；</li>
 *   <li>规则判定仍由 DSL 引擎执行，AI 结果只作为事实输入。</li>
 * </ul>
 *
 * <p>LLM 未配置时自动降级为关键词规则抽取，合同条款只会产出 FOUND/UNKNOWN（绝不把“没检索到”当成“缺失”）。
 */
@Service
public class AttachmentExtractionService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentExtractionService.class);

    private static final int MAX_CHARS = 24_000;

    /** 第二十一条（一）～（十三）必备条款；第（十四）项“其他条款”可选，不参与完整性判定。 */
    public static final Map<String, String> CONTRACT_TERMS = new LinkedHashMap<>();
    /** 第十五条（二）申报材料。 */
    public static final Map<String, String> MATERIALS = new LinkedHashMap<>();
    /** 第十五条（二）1 出租方案 9 项最低内容。 */
    public static final Map<String, String> PLAN_ITEMS = new LinkedHashMap<>();

    static {
        CONTRACT_TERMS.put("party", "当事人姓名/名称及住所");
        CONTRACT_TERMS.put("property", "物业坐落、面积、结构、装修、附属设施设备");
        CONTRACT_TERMS.put("use_term", "租赁用途、期限");
        CONTRACT_TERMS.put("rent", "租金标准及调整时间、幅度、支付方式");
        CONTRACT_TERMS.put("delivery", "物业交付日期");
        CONTRACT_TERMS.put("repair", "物业使用要求和修缮责任");
        CONTRACT_TERMS.put("safety", "物业安全管理工作内容及责任");
        CONTRACT_TERMS.put("sublease", "物业转租的约定");
        CONTRACT_TERMS.put("return_state", "返还时状态和增添物处置");
        CONTRACT_TERMS.put("change_terminate", "变更、解除合同的条件");
        CONTRACT_TERMS.put("breach", "违约责任");
        CONTRACT_TERMS.put("dispute", "合同纠纷的解决方式");
        CONTRACT_TERMS.put("law", "合同的法律适用");

        MATERIALS.put("material_plan", "出租方案");
        MATERIALS.put("material_form", "行政事业单位政府物业出租申报审批表");
        MATERIALS.put("material_base_proof", "公开招租底价依据 / 非公开评估报告备案");
        MATERIALS.put("material_ownership", "房屋所有权证、土地使用权证或权属承诺函");
        MATERIALS.put("material_coowner", "共有人同意证明、意向承租方主体证明、意向协议");
        MATERIALS.put("material_office_affairs", "事业单位办公用房出租的机关事务管理部门意见");
        MATERIALS.put("material_qualification", "承租资格条件说明及法制机构意见");

        PLAN_ITEMS.put("location", "拟出租物业的地理位置");
        PLAN_ITEMS.put("ownership", "产权情况");
        PLAN_ITEMS.put("status", "实物现状");
        PLAN_ITEMS.put("reason", "出租理由");
        PLAN_ITEMS.put("method", "招租方式");
        PLAN_ITEMS.put("area", "出租面积");
        PLAN_ITEMS.put("term", "出租期限");
        PLAN_ITEMS.put("price", "月租金评估价或底价");
        PLAN_ITEMS.put("operation", "是否以物业为主体对外委托运营");
    }

    private static final Map<String, String[]> TERM_KEYWORDS = new LinkedHashMap<>();
    private static final Map<String, String[]> MATERIAL_KEYWORDS = new LinkedHashMap<>();

    static {
        TERM_KEYWORDS.put("party", new String[]{"甲方", "乙方", "出租人", "承租人", "住所"});
        TERM_KEYWORDS.put("property", new String[]{"坐落", "建筑面积", "结构", "装修", "附属设施"});
        TERM_KEYWORDS.put("use_term", new String[]{"租赁用途", "用途", "租赁期限", "租期"});
        TERM_KEYWORDS.put("rent", new String[]{"租金", "调整", "支付"});
        TERM_KEYWORDS.put("delivery", new String[]{"交付"});
        TERM_KEYWORDS.put("repair", new String[]{"修缮", "维修"});
        TERM_KEYWORDS.put("safety", new String[]{"安全"});
        TERM_KEYWORDS.put("sublease", new String[]{"转租"});
        TERM_KEYWORDS.put("return_state", new String[]{"返还", "增添物", "腾退"});
        TERM_KEYWORDS.put("change_terminate", new String[]{"变更", "解除"});
        TERM_KEYWORDS.put("breach", new String[]{"违约"});
        TERM_KEYWORDS.put("dispute", new String[]{"争议", "纠纷", "仲裁", "诉讼"});
        TERM_KEYWORDS.put("law", new String[]{"法律适用", "适用法律"});

        MATERIAL_KEYWORDS.put("material_plan", new String[]{"出租方案"});
        MATERIAL_KEYWORDS.put("material_form", new String[]{"申报审批表", "审批表"});
        MATERIAL_KEYWORDS.put("material_base_proof", new String[]{"底价依据", "评估报告", "评估备案"});
        MATERIAL_KEYWORDS.put("material_ownership", new String[]{"房屋所有权证", "土地使用权证", "权属证明", "承诺函", "不动产权证"});
        MATERIAL_KEYWORDS.put("material_coowner", new String[]{"共有人", "营业执照", "身份证", "意向协议"});
        MATERIAL_KEYWORDS.put("material_office_affairs", new String[]{"机关事务"});
        MATERIAL_KEYWORDS.put("material_qualification", new String[]{"资格条件", "法制机构", "合法性审查"});
    }

    private final List<DocumentParser> parsers;
    private final FileTypeDetector detector;
    private final DeepSeekClient llm;
    private final ObjectMapper om = new ObjectMapper();

    public AttachmentExtractionService(List<DocumentParser> parsers, FileTypeDetector detector,
                                       DeepSeekClient llm) {
        this.parsers = parsers;
        this.detector = detector;
        this.llm = llm;
    }

    public record Source(String name, byte[] bytes) {
    }

    /** 没有可读附件时的空结果。 */
    public static final Result EMPTY = new Result(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
            "NONE", "没有可读附件文本", List.of());

    /** documents：本次读到的文件及其可读文本，供内容核查使用。 */
    public record Result(Map<String, Object> facts, Map<String, String> contractTerms,
                         Map<String, String> materials, Map<String, String> planItems,
                         Map<String, String> evidence, String source, String note,
                         List<Document> documents) {
    }

    /** 一份附件：name 是文件名，text 是可读文本。 */
    public record Document(String name, String text) {
    }

    /** 预审表单上传附件后的抽取。 */
    public Result extract(List<Source> sources) {
        List<String> notes = new ArrayList<>();
        List<Document> documents = parseAll(sources, notes);
        Result result = extractText(join(documents), notes.isEmpty() ? null : String.join("；", notes));
        return new Result(result.facts(), result.contractTerms(), result.materials(), result.planItems(),
                result.evidence(), result.source(), result.note(), documents);
    }

    /** 把附件逐份解析成文本；解析不了的文件记入 notes，不出现在结果里。 */
    public List<Document> parseAll(List<Source> sources, List<String> notes) {
        List<Document> documents = new ArrayList<>();
        for (Source source : sources) {
            String parsed = parse(source, notes);
            if (parsed != null && !parsed.isBlank()) {
                documents.add(new Document(source.name(), parsed));
            }
        }
        return documents;
    }

    /** 文档审核：从已解析的附件文本抽取事实。 */
    public Result extractDocuments(List<Document> documents, String note) {
        return extractText(join(documents), note);
    }

    private static String join(List<Document> documents) {
        StringBuilder text = new StringBuilder();
        for (Document document : documents) {
            text.append("\n\n===== ").append(document.name()).append(" =====\n").append(document.text());
        }
        return text.toString();
    }

    /** 文档审核：从已存附件抽取事实。 */
    public Result extractText(String rawText, String note) {
        String text = normalize(rawText == null ? "" : rawText);
        if (text.isBlank()) {
            return new Result(Map.of(), unknown(CONTRACT_TERMS.keySet()), unknown(MATERIALS.keySet()),
                    unknown(PLAN_ITEMS.keySet()), Map.of(), "NONE", note == null ? "没有可读附件文本" : note,
                    List.of());
        }
        Result llmResult = llmConfigured() ? byLlm(text) : null;
        if (llmResult != null) {
            return llmResult;
        }
        Result rule = byRules(text);
        return new Result(rule.facts(), rule.contractTerms(), rule.materials(), rule.planItems(),
                rule.evidence(), "RULE", note == null ? "LLM 未启用，按关键词抽取；未检索到一律标为 UNKNOWN" : note,
                List.of());
    }

    /** 数据库 snake_case 事实 → 前端 camelCase 表单补丁。 */
    public static Map<String, Object> toFormPatch(Map<String, Object> facts) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : facts.entrySet()) {
            String key = e.getKey();
            if (key.startsWith("contract_term_") || key.equals("contract_terms_complete")
                    || key.equals("contract_terms_missing")) {
                continue;
            }
            out.put(camel(key), e.getValue());
        }
        return out;
    }

    private Result byLlm(String text) {
        try {
            String system = "你是政府物业租赁申报材料的事实抽取器。只输出一个 JSON 对象，不输出解释、不输出 Markdown。"
                    + "所有判断必须有原文依据；严禁猜测或补全。"
                    + "合同条款和出租方案内容：已读到对应文件、且确认其中未载明该项时填 MISSING；"
                    + "只有完全没看到对应文件或无法判断时才填 UNKNOWN。";
            String user = prompt(limits(text));
            String raw = llm.chat("lease_attachment_extract", system, user);
            if (raw == null || raw.startsWith("[LLM_UNAVAILABLE]")) {
                return null;
            }
            JsonNode root = parseJson(raw);
            if (root == null) {
                log.warn("attachment extract: LLM 返回非 JSON，降级关键词抽取");
                return null;
            }
            Map<String, String> terms = statuses(root.path("contract_terms"), CONTRACT_TERMS.keySet());
            Map<String, String> materials = materialStatuses(root.path("materials"), MATERIALS.keySet());
            Map<String, String> planItems = planStatuses(root.path("plan_items"), PLAN_ITEMS.keySet());
            Map<String, String> evidence = stringMap(root.path("evidence"));
            Map<String, Object> facts = new LinkedHashMap<>();
            JsonNode fields = root.path("fields");
            if (fields.isObject()) {
                fields.fields().forEachRemaining(e -> {
                    Object value = coerce(e.getKey(), e.getValue());
                    if (value != null) facts.put(e.getKey(), value);
                });
            }
            applyTermFacts(facts, terms);
            applyPlanFacts(facts, planItems);
            String note = root.path("note").asText("");
            return new Result(facts, terms, materials, planItems, evidence, "LLM",
                    note.isBlank() ? null : note, List.of());
        } catch (Exception e) {
            log.warn("attachment extract via LLM failed: {}", e.getMessage());
            return null;
        }
    }

    private Result byRules(String text) {
        Map<String, String> terms = new LinkedHashMap<>();
        Map<String, String> evidence = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : TERM_KEYWORDS.entrySet()) {
            String hit = firstHit(text, e.getValue());
            terms.put(e.getKey(), hit == null ? "UNKNOWN" : "FOUND");
            if (hit != null) evidence.put(e.getKey(), hit);
        }
        Map<String, String> materials = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : MATERIAL_KEYWORDS.entrySet()) {
            String hit = firstHit(text, e.getValue());
            materials.put(e.getKey(), hit == null ? "UNKNOWN" : "FOUND");
        }
        // 关键词降级不判定出租方案 9 项内容：出现关键词不等于载明该项，统一 UNKNOWN。
        Map<String, String> planItems = unknown(PLAN_ITEMS.keySet());
        Map<String, Object> facts = new LinkedHashMap<>();
        putNumber(facts, "lease_term_months", numberAfter(text, "租期", "租赁期限"));
        putNumber(facts, "monthly_rent", numberAfter(text, "月租金", "租金"));
        putNumber(facts, "appraised_rent", numberAfter(text, "评估租金", "评估价"));
        putNumber(facts, "deposit_amount", numberAfter(text, "押金", "保证金"));
        putNumber(facts, "lease_area_sqm", numberAfter(text, "建筑面积", "面积"));
        putNumber(facts, "bidder_count", numberAfter(text, "报名人数"));
        putNumber(facts, "public_notice_days", numberAfter(text, "公示天数", "公示"));
        putText(facts, "supervisor_approval_no", textAfter(text, "主管部门批复", "批复文号"));
        putText(facts, "fiscal_filing_no", textAfter(text, "财政备案号", "备案号"));
        putText(facts, "city_approval_no", textAfter(text, "市政府同意", "政府同意"));
        putText(facts, "appraisal_filing_no", textAfter(text, "评估备案号", "评估报告备案"));
        if (text.contains("非公开")) facts.put("lease_method", "NON_PUBLIC");
        else if (text.contains("公开招租") || text.contains("公开竞价")) facts.put("lease_method", "PUBLIC");
        if (text.contains("机关事务")) facts.put("internal_decision_done", "DONE");
        applyTermFacts(facts, terms);
        return new Result(facts, terms, materials, planItems, evidence, "RULE", null, List.of());
    }

    private String prompt(String text) {
        StringBuilder sb = new StringBuilder();
        sb.append("请从以下租赁申报附件中抽取事实，输出 JSON：\n");
        sb.append("{\"contract_terms\":{...},\"materials\":{...},\"plan_items\":{...},\"fields\":{...},\"evidence\":{...},\"note\":\"\"}\n\n");
        sb.append("contract_terms 只能取 FOUND/MISSING/UNKNOWN，key 必须是：\n");
        CONTRACT_TERMS.forEach((k, v) -> sb.append("- ").append(k).append("：").append(v).append('\n'));
        sb.append("只有合同文本里明确缺少某一条款时才能填 MISSING；没看到合同或无法判断一律填 UNKNOWN。\n");
        sb.append("\nmaterials 只能取 FOUND/UNKNOWN，key 必须是：\n");
        MATERIALS.forEach((k, v) -> sb.append("- ").append(k).append("：").append(v).append('\n'));
        sb.append("只判断附件里是否找到对应材料；本次未上传、未检索到一律填 UNKNOWN，不要填 MISSING。\n");
        sb.append("\nplan_items 只能取 FOUND/MISSING/UNKNOWN，key 必须是出租方案 9 项内容：\n");
        PLAN_ITEMS.forEach((k, v) -> sb.append("- ").append(k).append("：").append(v).append('\n'));
        sb.append("如果附件中已经找到出租方案文本，但方案没有写到某一项，该项必须填 MISSING；只有完全没找到出租方案文本时才填 UNKNOWN。不要把“方案里没写”误填为 UNKNOWN。\n");
        sb.append("\nfields 可包含（没有把握就省略，不要编造）：\n");
        sb.append("lease_method(PUBLIC/NON_PUBLIC), nonpublic_reason(R1-R6/UNSPECIFIED), ");
        sb.append("lease_term_months(数字), monthly_rent(数字), appraised_rent(数字), deposit_amount(数字), ");
        sb.append("lease_area_sqm(数字), annual_rent(数字), bid_base_type(GUIDE/APPRAISAL/LAST_CONTRACT), ");
        sb.append("bidder_count(数字), public_notice_days(数字), platform_type(SZ_PUBLIC/THIRD_PARTY/NONE), ");
        sb.append("entity_type(GENERAL/UNHOOKED/INST_ENTERPRISE/INST_PUBLIC), property_use(OFFICE/COMMERCIAL/RESIDENTIAL/OTHER), ");
        sb.append("property_status(NORMAL/SEIZED/DANGEROUS/DISPUTE/COOWNER_REFUSED/OFFICE), ");
        sb.append("funding_source(FISCAL_RENTED/FINANCE_LEASE/OWN/OTHER), ");
        sb.append("supervisor_approval_no, fiscal_filing_no, city_approval_no, appraisal_filing_no, ");
        sb.append("internal_decision_done(DONE/NOT_DONE/UNKNOWN), ownership_proof_type(CERT/COMMITMENT/NONE), ");
        sb.append("office_affairs_opinion_no, qualification_conditions(true/false), legal_review_no, ");
        sb.append("property_coowned(true/false), nonpublic_tenant_proof(true/false), nonpublic_intent_agreement(true/false), ");
        sb.append("contract_end_date(yyyy-MM-dd), contract_signed_date(yyyy-MM-dd), approval_date(yyyy-MM-dd), ");
        sb.append("sublease_clause(true/false), rent_adjust_clause(true/false)\n");
        sb.append("property_coowned / nonpublic_tenant_proof / nonpublic_intent_agreement：只有附件明确体现时才填 true；"
                + "没看到或无法判断就省略，不要填 false。\n");
        sb.append("\nevidence：每个 FOUND/MISSING 的 key 对应一句原文依据（不超过 60 字）。\n");
        sb.append("\n附件文本：\n").append(text);
        return sb.toString();
    }

    private String limits(String text) {
        return text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) : text;
    }

    private boolean llmConfigured() {
        try {
            return llm.isConfigured();
        } catch (Exception e) {
            return false;
        }
    }

    private JsonNode parseJson(String raw) {
        String s = raw.trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return om.readTree(s.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, String> statuses(JsonNode node, Iterable<String> keys) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : keys) {
            String value = node.path(key).asText("UNKNOWN").trim().toUpperCase();
            out.put(key, value.equals("FOUND") || value.equals("MISSING") ? value : "UNKNOWN");
        }
        return out;
    }

    private Map<String, String> planStatuses(JsonNode node, Iterable<String> keys) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : keys) {
            String value = node.path(key).asText("UNKNOWN").trim().toUpperCase();
            out.put(key, value.equals("FOUND") || value.equals("MISSING") ? value : "UNKNOWN");
        }
        return out;
    }

    private void applyPlanFacts(Map<String, Object> facts, Map<String, String> planItems) {
        for (Map.Entry<String, String> e : planItems.entrySet()) {
            String field = "material_plan_" + e.getKey();
            if ("FOUND".equals(e.getValue())) facts.put(field, true);
            else if ("MISSING".equals(e.getValue())) facts.put(field, false);
        }
    }

    private Map<String, String> stringMap(JsonNode node) {
        Map<String, String> out = new LinkedHashMap<>();
        if (node.isObject()) {
            node.fields().forEachRemaining(e -> {
                String v = e.getValue().asText("");
                if (!v.isBlank()) out.put(e.getKey(), v.length() > 160 ? v.substring(0, 160) : v);
            });
        }
        return out;
    }

    private void applyTermFacts(Map<String, Object> facts, Map<String, String> terms) {
        List<String> missing = new ArrayList<>();
        boolean anyUnknown = false;
        for (Map.Entry<String, String> e : terms.entrySet()) {
            String status = e.getValue();
            if ("MISSING".equals(status)) missing.add(CONTRACT_TERMS.get(e.getKey()));
            if ("UNKNOWN".equals(status)) anyUnknown = true;
            String field = "contract_term_" + e.getKey();
            if ("FOUND".equals(status)) facts.put(field, true);
            else if ("MISSING".equals(status)) facts.put(field, false);
        }
        if (!missing.isEmpty()) {
            facts.put("contract_terms_complete", false);
            facts.put("contract_terms_missing", String.join("、", missing));
        } else if (!anyUnknown) {
            facts.put("contract_terms_complete", true);
        }
    }

    private Map<String, String> materialStatuses(JsonNode node, Iterable<String> keys) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : keys) {
            // 申报材料只区分“已找到/未检出”：本次没上传或没检索到，不等于政策意义上的缺失。
            String value = node.path(key).asText("UNKNOWN").trim().toUpperCase();
            out.put(key, value.equals("FOUND") ? "FOUND" : "UNKNOWN");
        }
        return out;
    }

    private Object coerce(String field, JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        if (node.isNumber()) {
            return node.isIntegralNumber() ? node.asLong() : node.asDouble();
        }
        if (node.isBoolean()) return node.asBoolean();
        String text = node.asText("").trim();
        if (text.isEmpty() || "UNKNOWN".equalsIgnoreCase(text)) return null;
        if (isNumberField(field)) {
            try {
                return text.contains(".") ? Double.valueOf(text) : Long.valueOf(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (isBoolField(field)) {
            if (text.equalsIgnoreCase("true") || text.equals("是")) return true;
            if (text.equalsIgnoreCase("false") || text.equals("否")) return false;
            return null;
        }
        return text;
    }

    private static boolean isNumberField(String field) {
        return switch (field) {
            case "lease_term_months", "monthly_rent", "appraised_rent", "deposit_amount", "lease_area_sqm",
                 "annual_rent", "bidder_count", "public_notice_days", "original_base_rent" -> true;
            default -> false;
        };
    }

    private static boolean isBoolField(String field) {
        return switch (field) {
            case "qualification_conditions", "sublease_clause", "rent_adjust_clause",
                 "material_plan_submitted", "material_plan_location", "material_plan_ownership",
                 "material_plan_status", "material_plan_reason", "material_plan_method",
                 "material_plan_area", "material_plan_term", "material_plan_price",
                 "material_plan_operation", "material_form_submitted", "property_coowned",
                 "nonpublic_tenant_proof", "nonpublic_intent_agreement" -> true;
            default -> false;
        };
    }

    private String parse(Source source, List<String> notes) {
        if (source == null || source.bytes() == null || source.bytes().length == 0) {
            return null;
        }
        FileKind kind = detector.detect(source.name(), source.bytes());
        DocumentParser parser = parsers.stream().filter(p -> p.supports(kind)).findFirst().orElse(null);
        if (parser == null) {
            notes.add(source.name() + " 格式不支持（" + kind + "）");
            return null;
        }
        try {
            ParsedDocument doc = parser.parse(source.bytes(), source.name(), sha256(source.bytes()));
            if (doc == null || doc.text() == null) {
                notes.add(source.name() + " 没有可读文本");
                return null;
            }
            return doc.text();
        } catch (Exception e) {
            notes.add(source.name() + " 解析失败：" + e.getMessage());
            log.warn("attachment parse failed name={} kind={}", source.name(), kind, e);
            return null;
        }
    }

    private static String normalize(String text) {
        return text.replace("\r", "\n").replaceAll("[\\t\\u3000]+", " ")
                .replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static String firstHit(String text, String[] keywords) {
        for (String keyword : keywords) {
            int idx = text.indexOf(keyword);
            if (idx >= 0) {
                int end = Math.min(text.length(), idx + 60);
                return text.substring(idx, end).replaceAll("\\s+", " ");
            }
        }
        return null;
    }

    private static String textAfter(String text, String... labels) {
        for (String label : labels) {
            Matcher m = Pattern.compile(label + "\\s*[:：]\\s*([^；;\\n]+)").matcher(text);
            if (m.find()) {
                String v = m.group(1).trim();
                return v.isEmpty() ? null : v;
            }
        }
        return null;
    }

    private static Long numberAfter(String text, String... labels) {
        String raw = textAfter(text, labels);
        if (raw == null) return null;
        Matcher m = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(raw.replace(",", ""));
        return m.find() ? Math.round(Double.parseDouble(m.group(1))) : null;
    }

    private static void putNumber(Map<String, Object> facts, String field, Long value) {
        if (value != null) facts.put(field, value);
    }

    private static void putText(Map<String, Object> facts, String field, String value) {
        if (value != null && !value.isBlank()) facts.put(field, value);
    }

    private static Map<String, String> unknown(Iterable<String> keys) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : keys) out.put(key, "UNKNOWN");
        return out;
    }

    private static String camel(String snake) {
        StringBuilder sb = new StringBuilder();
        boolean upper = false;
        for (char c : snake.toCharArray()) {
            if (c == '_') {
                upper = true;
            } else if (upper) {
                sb.append(Character.toUpperCase(c));
                upper = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String sha256(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "attachment";
        }
    }
}
