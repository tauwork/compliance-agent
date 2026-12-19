package com.pcmvp.review.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.agent.service.FieldGuide;
import com.pcmvp.agent.service.FieldGuideRegistry;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.FileTypeDetector;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import com.pcmvp.policy.ingest.parser.DocumentParser;
import com.pcmvp.rule.model.MaterialChecklistItem;
import com.pcmvp.rule.service.EntryGateService;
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
 * 附件事实抽取：把合同、批复、备案、权属证明等附件读成结构化事实。
 *
 * <p>定位是“带证据的预填”，不是“AI 下结论”：
 * <ul>
 *   <li>要核对的材料与应写明内容全部来自本条线的材料核对模板（同条线已发布规则的 declaration_material 条件），
 *       不再内置任何政策条款清单；</li>
 *   <li>每项只输出 FOUND / MISSING / UNKNOWN，找不到证据一律 UNKNOWN，不猜；</li>
 *   <li>规则判定仍由 DSL 引擎执行，AI 结果只作为事实输入。</li>
 * </ul>
 *
 * <p>LLM 未配置时自动降级为关键词规则抽取字段；材料与内容一律 UNKNOWN（绝不把“没检索到”当成“缺失”）。
 */
@Service
public class AttachmentExtractionService {

    private static final Logger log = LoggerFactory.getLogger(AttachmentExtractionService.class);

    private static final int MAX_CHARS = 24_000;

    /** 内容项的键：材料名 + 分隔符 + 应写明内容。 */
    private static final String CONTENT_SEPARATOR = "｜";

    private final List<DocumentParser> parsers;
    private final FileTypeDetector detector;
    private final DeepSeekClient llm;
    private final FieldGuideRegistry fieldGuide;
    private final EntryGateService entryGate;
    private final ObjectMapper om = new ObjectMapper();

    public AttachmentExtractionService(List<DocumentParser> parsers, FileTypeDetector detector,
                                       DeepSeekClient llm, FieldGuideRegistry fieldGuide,
                                       EntryGateService entryGate) {
        this.parsers = parsers;
        this.detector = detector;
        this.llm = llm;
        this.fieldGuide = fieldGuide;
        this.entryGate = entryGate;
    }

    /** 附件来源：slot 为入口配置的槽位 key（可空），用于在附件标题上标注材料槽位。 */
    public record Source(String name, byte[] bytes, String slot) {
        public Source(String name, byte[] bytes) {
            this(name, bytes, null);
        }
    }

    /** 没有可读附件时的空结果。 */
    public static final Result EMPTY = new Result(Map.of(), Map.of(), Map.of(), Map.of(),
            "NONE", "没有可读附件文本", List.of());

    /**
     * @param materials 材料名 → FOUND / UNKNOWN
     * @param contents  「材料名｜应写明内容」→ FOUND / MISSING / UNKNOWN
     * @param documents 本次读到的文件及其可读文本，供内容核查使用
     */
    public record Result(Map<String, Object> facts, Map<String, String> materials,
                         Map<String, String> contents, Map<String, String> evidence,
                         String source, String note, List<Document> documents) {
    }

    /** 一份附件：name 是文件名，text 是可读文本，slotLabel 是槽位标签（可空）。 */
    public record Document(String name, String text, String slotLabel) {
        public Document(String name, String text) {
            this(name, text, null);
        }
    }

    /** 预审表单上传附件后的抽取。template 是本条线的材料核对模板。 */
    public Result extract(List<Source> sources, List<MaterialChecklistItem> template) {
        List<String> notes = new ArrayList<>();
        List<Document> documents = parseAll(sources, notes);
        Result result = extractText(join(documents), notes.isEmpty() ? null : String.join("；", notes), template);
        return new Result(result.facts(), result.materials(), result.contents(), result.evidence(),
                result.source(), result.note(), documents);
    }

    /** 把附件逐份解析成文本；解析不了的文件记入 notes，不出现在结果里。 */
    public List<Document> parseAll(List<Source> sources, List<String> notes) {
        List<Document> documents = new ArrayList<>();
        for (Source source : sources) {
            String parsed = parse(source, notes);
            if (parsed != null && !parsed.isBlank()) {
                documents.add(new Document(source.name(), parsed, slotLabel(source.slot())));
            }
        }
        return documents;
    }

    /** 槽位 key → 展示标签（来自入口准入配置）；未知槽位原样返回 key。 */
    private String slotLabel(String slot) {
        if (slot == null || slot.isBlank()) return null;
        for (EntryGateService.Slot s : entryGate.slots("lease")) {
            if (s.key().equals(slot)) return s.label();
        }
        return slot;
    }

    private static String join(List<Document> documents) {
        StringBuilder text = new StringBuilder();
        for (Document document : documents) {
            String label = document.slotLabel();
            String title = (label == null || label.isBlank() ? "" : "[" + label + "] ") + document.name();
            text.append("\n\n===== ").append(title).append(" =====\n").append(document.text());
        }
        return text.toString();
    }

    /** 从附件文本抽取事实；template 为空时只抽字段。 */
    public Result extractText(String rawText, String note, List<MaterialChecklistItem> template) {
        List<MaterialChecklistItem> items = template == null ? List.of() : template;
        String text = normalize(rawText == null ? "" : rawText);
        if (text.isBlank()) {
            return new Result(Map.of(), unknown(materialNames(items)), unknown(contentKeys(items)), Map.of(),
                    "NONE", note == null ? "没有可读附件文本" : note, List.of());
        }
        Result llmResult = llmConfigured() ? byLlm(text, items) : null;
        if (llmResult != null) {
            return llmResult;
        }
        Result rule = byRules(text);
        return new Result(rule.facts(), unknown(materialNames(items)), unknown(contentKeys(items)), Map.of(),
                "RULE", note == null ? "LLM 未启用，按关键词抽取字段；材料与内容一律标为 UNKNOWN" : note, List.of());
    }

    /**
     * 抽取结果 → 解释器材料事实键（material:&lt;材料名&gt; / material_content:&lt;材料名&gt;:&lt;内容&gt;）。
     * FOUND 记为 true；UNKNOWN/MISSING 记为 false，沿用 fail-closed 语义。
     */
    public static Map<String, Object> materialFacts(Result result) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (result == null) {
            return out;
        }
        for (Map.Entry<String, String> e : result.materials().entrySet()) {
            String name = e.getKey() == null ? "" : e.getKey().trim();
            if (!name.isBlank()) {
                out.put("material:" + name, "FOUND".equals(e.getValue()));
            }
        }
        for (Map.Entry<String, String> e : result.contents().entrySet()) {
            String key = e.getKey() == null ? "" : e.getKey();
            int idx = key.indexOf(CONTENT_SEPARATOR);
            if (idx <= 0) {
                continue;
            }
            String name = key.substring(0, idx).trim();
            String content = key.substring(idx + CONTENT_SEPARATOR.length()).trim();
            if (!name.isBlank() && !content.isBlank()) {
                out.put("material_content:" + name + ":" + content, "FOUND".equals(e.getValue()));
            }
        }
        return out;
    }

    /** 数据库 snake_case 事实 → 前端 camelCase 表单补丁。 */
    public static Map<String, Object> toFormPatch(Map<String, Object> facts) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : facts.entrySet()) {
            out.put(camel(e.getKey()), e.getValue());
        }
        return out;
    }

    private Result byLlm(String text, List<MaterialChecklistItem> template) {
        try {
            String system = "你是租赁申报材料的事实抽取器。只输出一个 JSON 对象，不输出解释、不输出 Markdown。"
                    + "所有判断必须有原文依据；严禁猜测或补全。"
                    + "应写明内容：已读到对应材料、且确认其中未载明该项时填 MISSING；"
                    + "只有完全没看到对应材料或无法判断时才填 UNKNOWN。";
            String user = prompt(limits(text), template);
            String raw = llm.chat("lease_attachment_extract", system, user);
            if (raw == null || raw.startsWith("[LLM_UNAVAILABLE]")) {
                return null;
            }
            JsonNode root = parseJson(raw);
            if (root == null) {
                log.warn("attachment extract: LLM 返回非 JSON，降级关键词抽取");
                return null;
            }
            Map<String, String> materials = statuses(root.path("materials"), materialNames(template), false);
            Map<String, String> contents = statuses(root.path("contents"), contentKeys(template), true);
            Map<String, String> evidence = stringMap(root.path("evidence"));
            Map<String, Object> facts = new LinkedHashMap<>();
            JsonNode fields = root.path("fields");
            if (fields.isObject()) {
                fields.fields().forEachRemaining(e -> {
                    Object value = coerce(e.getKey(), e.getValue());
                    if (value != null) facts.put(e.getKey(), value);
                });
            }
            String note = root.path("note").asText("");
            return new Result(facts, materials, contents, evidence, "LLM",
                    note.isBlank() ? null : note, List.of());
        } catch (Exception e) {
            log.warn("attachment extract via LLM failed: {}", e.getMessage());
            return null;
        }
    }

    private Result byRules(String text) {
        Map<String, Object> facts = new LinkedHashMap<>();
        putNumber(facts, "lease_term_months", numberAfter(text, "租期", "租赁期限"));
        putNumber(facts, "monthly_rent", numberAfter(text, "月租金", "租金"));
        putNumber(facts, "appraised_rent", numberAfter(text, "评估租金", "评估价"));
        putNumber(facts, "deposit_amount", numberAfter(text, "押金", "保证金"));
        putNumber(facts, "lease_area_sqm", numberAfter(text, "建筑面积", "面积"));
        putNumber(facts, "bidder_count", numberAfter(text, "报名人数", "意向承租人数", "符合条件的意向承租人数量"));
        putNumber(facts, "public_notice_days", numberAfter(text, "公示天数", "公示"));
        putText(facts, "supervisor_approval_no", textAfter(text, "主管部门批复", "批复文号"));
        putText(facts, "fiscal_filing_no", textAfter(text, "财政备案号", "备案号"));
        putText(facts, "city_approval_no", textAfter(text, "市政府同意", "政府同意"));
        putText(facts, "appraisal_filing_no", textAfter(text, "评估备案号", "评估报告备案"));
        String leaseMethod = LeaseMethodTextParser.extractLeaseMethod(text);
        if (leaseMethod != null) facts.put("lease_method", leaseMethod);
        String tradeMethod = LeaseMethodTextParser.extractTradeMethod(text);
        if (tradeMethod != null) facts.put("lease_trade_method", tradeMethod);
        if (text.contains("机关事务")) facts.put("internal_decision_done", "DONE");
        return new Result(facts, Map.of(), Map.of(), Map.of(), "RULE", null, List.of());
    }

    private String prompt(String text, List<MaterialChecklistItem> template) {
        StringBuilder sb = new StringBuilder();
        sb.append("请从以下租赁申报附件中抽取事实，输出 JSON：\n");
        sb.append("{\"materials\":{...},\"contents\":{...},\"fields\":{...},\"evidence\":{...},\"note\":\"\"}\n\n");
        sb.append("materials：key 必须是下列材料名，值只能取 FOUND/UNKNOWN");
        sb.append("（只判断附件里是否找到该材料；本次未上传、未检索到一律填 UNKNOWN，不要填 MISSING）：\n");
        for (String name : materialNames(template)) {
            sb.append("- ").append(name).append('\n');
        }
        if (materialNames(template).isEmpty()) {
            sb.append("（本次没有需要核对的材料）\n");
        }
        sb.append("\ncontents：key 必须是「材料名").append(CONTENT_SEPARATOR).append("应写明内容」，值只能取 FOUND/MISSING/UNKNOWN：\n");
        for (String key : contentKeys(template)) {
            sb.append("- ").append(key).append('\n');
        }
        if (contentKeys(template).isEmpty()) {
            sb.append("（本次没有需要核对的内容）\n");
        }
        sb.append("已找到该材料、且确认其中未载明该项内容时填 MISSING；没看到该材料或无法判断一律填 UNKNOWN。\n");
        sb.append("\n附件标题会标注材料槽位（例如 [上一次租赁合同]），请按字段说明指定的来源读取：");
        sb.append("原合同字段只取上一轮合同槽位，本次字段取本次合同槽位；报告类字段依据对应报告材料及附件整体判断；");
        sb.append("槽位只作来源提示，不改变「找不到证据就不填/UNKNOWN」的语义。\n");
        sb.append("\nfields：字段指南中声明了「无法判断」取值（unknownValue）或说明为核验状态必须四态选一的字段必须给出一个取值，");
        sb.append("无法判断时填该字段说明里的「无法判断」取值，不得省略；其余字段没有把握就省略，不要编造：\n");
        fieldGuide.renderFieldLines(sb, "lease");
        sb.append("\nevidence：每个 FOUND/MISSING 的 key，以及 fields 中每个已填字段的字段名，各对应一句原文依据（不超过 60 字；fields 无原文依据的字段可省略）。\n");
        sb.append("\n附件文本：\n").append(text);
        return sb.toString();
    }

    private static List<String> materialNames(List<MaterialChecklistItem> template) {
        List<String> names = new ArrayList<>();
        if (template != null) {
            for (MaterialChecklistItem item : template) {
                if (item != null && item.materialName() != null && !item.materialName().isBlank()
                        && !names.contains(item.materialName())) {
                    names.add(item.materialName());
                }
            }
        }
        return names;
    }

    private static List<String> contentKeys(List<MaterialChecklistItem> template) {
        List<String> keys = new ArrayList<>();
        if (template != null) {
            for (MaterialChecklistItem item : template) {
                if (item == null || item.materialName() == null || item.contents() == null) {
                    continue;
                }
                for (String content : item.contents()) {
                    if (content == null || content.isBlank()) {
                        continue;
                    }
                    String key = item.materialName() + CONTENT_SEPARATOR + content;
                    if (!keys.contains(key)) {
                        keys.add(key);
                    }
                }
            }
        }
        return keys;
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

    private Map<String, String> statuses(JsonNode node, List<String> keys, boolean allowMissing) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : keys) {
            String value = node.path(key).asText("UNKNOWN").trim().toUpperCase();
            boolean valid = value.equals("FOUND") || (allowMissing && value.equals("MISSING"));
            out.put(key, valid ? value : "UNKNOWN");
        }
        return out;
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

    /** 按 field-guide 元数据转换类型与校验枚举/unknownValue；缺失或无法解析返回 null（不填默认值）。 */
    private Object coerce(String field, JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        if (node.isNumber()) {
            return node.isIntegralNumber() ? node.asLong() : node.asDouble();
        }
        if (node.isBoolean()) return node.asBoolean();
        String text = node.asText("").trim();
        if (text.isEmpty()) return null;
        FieldGuide.FieldEntry def = fieldGuide.fieldDef(field);
        String type = def == null ? "string" : def.resolvedType();
        switch (type) {
            case "number": {
                try {
                    return text.contains(".") ? Double.valueOf(text) : Long.valueOf(text);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            case "bool": {
                if (text.equalsIgnoreCase("true") || text.equals("是")) return true;
                if (text.equalsIgnoreCase("false") || text.equals("否")) return false;
                return null;
            }
            case "enum": {
                boolean hasUnknown = def.getUnknownValue() != null && !def.getUnknownValue().isBlank();
                if ("UNKNOWN".equalsIgnoreCase(text)) {
                    return hasUnknown ? def.getUnknownValue() : null;
                }
                if (def.hasValues() && !def.getValues().contains(text)) {
                    return hasUnknown ? def.getUnknownValue() : text;
                }
                return text;
            }
            default:
                return "UNKNOWN".equalsIgnoreCase(text) ? null : text;
        }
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
        return text.replace("\r", "\n").replaceAll("[\\t\u3000]+", " ")
                .replaceAll("\\n{3,}", "\n\n").trim();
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

    private static Map<String, String> unknown(List<String> keys) {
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
