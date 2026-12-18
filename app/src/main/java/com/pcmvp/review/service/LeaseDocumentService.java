package com.pcmvp.review.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.llm.UserContext;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.BizDocumentFile;
import com.pcmvp.review.mapper.BizDocumentMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 资产租赁单据：从合同附件回填固定表单，并生成审核契约。
 * 审核契约是下一步大模型的输入：按规则判断是否合规，不核对表单是否与合同原文一致。
 */
@Service
public class LeaseDocumentService {

    private static final Logger log = LoggerFactory.getLogger(LeaseDocumentService.class);
    private static final int MAX_CHARS = 16_000;

    private final DocumentReviewService documents;
    private final BizDocumentMapper documentMapper;
    private final AttachmentExtractionService extraction;
    private final DeepSeekClient llm;
    private final ObjectMapper om = new ObjectMapper();

    /** 后台契约生成状态：单据ID → 当前/最近一次任务状态；仅内存态，进程重启后回到 IDLE。 */
    private final Map<Long, ExtractionStatus> extractionStatus = new ConcurrentHashMap<>();

    /** 每次契约生成任务的编号，用于丢弃过期任务（同一单据重复上传时只保留最后一次结果）。 */
    private final Map<Long, Long> extractionToken = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong tokenSeq = new java.util.concurrent.atomic.AtomicLong();

    /** 审核契约生成任务状态：RUNNING / DONE / FAILED；没有任务时为 IDLE。 */
    public record ExtractionStatus(String state, String message) {
    }

    public LeaseDocumentService(DocumentReviewService documents, BizDocumentMapper documentMapper,
                                AttachmentExtractionService extraction, DeepSeekClient llm) {
        this.documents = documents;
        this.documentMapper = documentMapper;
        this.extraction = extraction;
        this.llm = llm;
    }

    /** 查询最近一次审核契约生成任务的状态。 */
    public ExtractionStatus extractionStatus(long id) {
        ExtractionStatus status = extractionStatus.get(id);
        return status == null ? new ExtractionStatus("IDLE", "") : status;
    }

    /** 同步解析合同附件并回填表单，立即返回最新单据详情；审核契约放到后台线程异步生成。 */
    public Map<String, Object> extract(long id) {
        requireLeaseDocument(id);
        BizDocumentFile file = latestContract(id);
        if (file == null) {
            throw new IllegalArgumentException("请先上传合同附件");
        }
        byte[] bytes = documents.bytesOf(file);
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("合同附件无法读取");
        }
        List<String> notes = new ArrayList<>();
        List<AttachmentExtractionService.Document> parsed = extraction.parseAll(
                List.of(new AttachmentExtractionService.Source(file.getFileName(), bytes)), notes);
        if (parsed.isEmpty()) {
            throw new IllegalArgumentException(notes.isEmpty() ? "合同附件没有可读文本" : notes.get(0));
        }
        String text = parsed.get(0).text();
        Map<String, Object> form = fillForm(text);
        String note = "合同附件抽取";
        if (!notes.isEmpty()) {
            note = note + "（" + String.join("；", notes) + "）";
        }
        documents.saveForm(id, form, null, note);
        BizDocument saved = documentMapper.selectById(id);
        int versionNo = saved.getFormVersion() == null ? 0 : saved.getFormVersion();
        startContract(id, saved.getStage(), text, form, versionNo);
        return documents.detail(id);
    }

    private void startContract(long id, String stage, String text, Map<String, Object> form, int versionNo) {
        long token = tokenSeq.incrementAndGet();
        extractionToken.put(id, token);
        extractionStatus.put(id, new ExtractionStatus("RUNNING", "正在生成审核契约…"));
        Long userId = UserContext.get();
        Thread.ofVirtual().start(() -> runContract(id, stage, text, form, versionNo, token, userId));
    }

    private void runContract(long id, String stage, String text, Map<String, Object> form,
                             int versionNo, long token, Long userId) {
        try {
            if (userId != null) UserContext.set(userId);
            Map<String, Object> contract = withProcessOverrides(buildContract(text, form, versionNo), stage);
            if (!Long.valueOf(token).equals(extractionToken.get(id))) {
                return;
            }
            documents.replaceLatestContract(id, writeContract(contract));
            extractionStatus.put(id, new ExtractionStatus("DONE", "已生成审核契约"));
        } catch (Exception e) {
            String message = e.getMessage() == null || e.getMessage().isBlank() ? "审核契约生成失败" : e.getMessage();
            log.warn("lease contract generate failed documentId={} reason={}", id, message, e);
            if (Long.valueOf(token).equals(extractionToken.get(id))) {
                extractionStatus.put(id, new ExtractionStatus("FAILED", message));
            }
        } finally {
            UserContext.clear();
        }
    }

    /** 用最新版本的表单重写审核契约并写回该版本。保存路径只用规则装配，不调用大模型。 */
    public Map<String, Object> rewriteContract(long id) {
        BizDocument doc = documentMapper.selectById(id);
        if (doc == null) {
            throw new IllegalArgumentException("单据不存在");
        }
        if (!"lease".equals(doc.getScenario()) && !"process".equals(doc.getStage())) {
            return documents.detail(id);
        }
        Map<String, Object> form = readForm(doc.getFormJson());
        int versionNo = doc.getFormVersion() == null ? 0 : doc.getFormVersion();
        Map<String, Object> contract = finishContract(contractByRules(contractText(id), form), form, versionNo);
        return documents.replaceLatestContract(id, writeContract(withProcessOverrides(contract, doc.getStage())));
    }

    private Map<String, Object> withProcessOverrides(Map<String, Object> contract, String stage) {
        if ("process".equals(stage)) {
            contract.put("documentType", "临时单据");
            contract.put("purpose", "供下一步大模型判断是否符合审核规则");
        }
        return contract;
    }

    private BizDocument requireLeaseDocument(long id) {
        BizDocument doc = documentMapper.selectById(id);
        if (doc == null) {
            throw new IllegalArgumentException("单据不存在");
        }
        if (!"lease".equals(doc.getScenario()) && !"process".equals(doc.getStage())) {
            throw new IllegalArgumentException("只有资产租赁单据可以从合同回填");
        }
        return doc;
    }

    private BizDocumentFile latestContract(long id) {
        BizDocumentFile contract = null;
        BizDocumentFile any = null;
        for (BizDocumentFile file : documents.filesOf(id)) {
            if (any == null) any = file;
            if ("contract".equals(file.getSlot())) {
                contract = file;
                break;
            }
        }
        return contract != null ? contract : any;
    }

    private Map<String, Object> fillForm(String text) {
        Map<String, Object> llmForm = llmConfigured() ? formByLlm(text) : null;
        Map<String, Object> ruleForm = formByRules(text);
        if (llmForm == null) return ruleForm;
        for (Map.Entry<String, Object> entry : ruleForm.entrySet()) {
            Object current = llmForm.get(entry.getKey());
            if (current == null || String.valueOf(current).isBlank() || "[]".equals(String.valueOf(current))) {
                llmForm.put(entry.getKey(), entry.getValue());
            }
        }
        if (!llmForm.containsKey("partiesA") || !(llmForm.get("partiesA") instanceof List<?> list) || list.isEmpty()) {
            llmForm.put("partiesA", ruleForm.get("partiesA"));
        }
        if (!llmForm.containsKey("partiesB") || !(llmForm.get("partiesB") instanceof List<?> list) || list.isEmpty()) {
            llmForm.put("partiesB", ruleForm.get("partiesB"));
        }
        if (!llmForm.containsKey("partiesC") || !(llmForm.get("partiesC") instanceof List<?> listC) || listC.isEmpty()) {
            llmForm.put("partiesC", ruleForm.get("partiesC"));
        }
        return llmForm;
    }

    private Map<String, Object> formByLlm(String text) {
        try {
            String system = "你是租赁合同的表单抽取器。只输出一个 JSON 对象，不要 Markdown，不要解释。"
                    + "只填写合同原文能直接确认的值，确认不了的字符串留空、数字留 null、名单留空数组。禁止猜测。";
            String user = "从下面的合同抽取资产租赁单据字段，键名必须使用这些英文键："
                    + "tradeType, applyDate, onExchange, leaseTradeMethod, subleaseSupport, partiesA, partiesB, partiesC, contractNo, signType, "
                    + "propertyPick, propertyName, tenantAddress, leaseArea, ownership, guidePrice, rentType, "
                    + "splitUnitPrice, leaseStart, leaseEnd, rentIncrease, freePeriod, deposit, purpose, "
                    + "waterFee, electricFee, gasFee, propertyFee, otherFee, remark。"
                    + "tradeType 固定为物业租赁。leaseTradeMethod 只能取 OPEN_BIDDING、AUCTION、"
                    + "COMPETITIVE_NEGOTIATION、SINGLE_SOURCE_NEGOTIATION、DIRECT_AGREEMENT、OTHER 或留空，"
                    + "只填合同文本明确采用的一个交易方式。"
                    + "subleaseSupport 只能取 COMPLETE、MISSING 或留空。"
                    + "propertyPick 只能是选择绑定或手动输入。"
                    + "rentType 只能是正常租金或其他类租金。splitUnitPrice、rentIncrease 只能是是或否。"
                    + "freePeriod 只能是无、十五日、一个月、两个月、三个月、四个月、六个月、八个月、其它。"
                    + "日期用 YYYY-MM-DD。partiesA 每项含 partyType,name,creditCode,principal,phone。"
                    + "partiesB 每项含 partyType,name,idType,idNo,phone。partiesC 每项含 name,idType,idNo,phone。\n\n"
                    + limit(text);
            String raw = llm.chat("lease_form_extract", system, user);
            if (raw == null || raw.startsWith("[LLM_UNAVAILABLE]")) return null;
            JsonNode root = parse(raw);
            if (root == null || !root.isObject()) return null;
            Map<String, Object> form = blankForm();
            root.fields().forEachRemaining(entry -> {
                if (form.containsKey(entry.getKey())) {
                    form.put(entry.getKey(), om.convertValue(entry.getValue(), Object.class));
                }
            });
            form.put("tradeType", "物业租赁");
            return form;
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, Object> formByRules(String text) {
        String cleaned = text.replace('|', ' ').replace('\u00a0', ' ');
        Map<String, Object> form = blankForm();
        String partyA = labelValue(cleaned, "甲方");
        String partyB = labelValue(cleaned, "乙方");
        if (!partyA.isBlank()) {
            form.put("partiesA", List.of(party("出租方", partyA, labelValue(cleaned, "统一社会信用代码"))));
        }
        if (!partyB.isBlank()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("partyType", "承租方");
            row.put("name", partyB);
            row.put("idType", labelValue(cleaned, "证件类型"));
            row.put("idNo", labelValue(cleaned, "证件号码"));
            row.put("phone", labelValue(cleaned, "联系电话"));
            form.put("partiesB", List.of(row));
        }
        String partyC = labelValue(cleaned, "丙方");
        if (!partyC.isBlank()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", partyC);
            row.put("idType", "");
            row.put("idNo", "");
            row.put("phone", "");
            form.put("partiesC", List.of(row));
        }
        form.put("contractNo", labelValue(cleaned, "合同编号"));
        String tradeMethod = LeaseMethodTextParser.extractTradeMethod(cleaned);
        form.put("leaseTradeMethod", tradeMethod == null ? "" : tradeMethod);
        String located = first(cleaned, "位于\\s*([^，。\\n]{6,80})");
        form.put("propertyName", located.isBlank() ? labelValue(cleaned, "房屋坐落|物业名称|坐落") : located);
        String address = labelValue(cleaned, "证件地址|通讯地址|联系地址");
        form.put("tenantAddress", address);
        form.put("leaseArea", token(cleaned, "建筑面积(?:约为)?\\s*([0-9]+(?:\\.[0-9]+)?|[Xx*＊]{1,8})"));
        form.put("ownership", labelValue(cleaned, "权属|所有权"));
        String monthly = first(cleaned, "租金标准[:：]\\s*人民币\\s*(\\S+)");
        form.put("deposit", token(cleaned, "(?:租赁保证金|押金|保证金)[:：]?\\s*(?:人民币\\s*)?([0-9]+(?:\\.[0-9]+)?|[Xx*＊]{1,8})"));
        String purpose = first(cleaned, "作为(?:单一的)?\\s*([^，。\\n]{1,12})用途");
        form.put("purpose", purpose.isBlank() ? labelValue(cleaned, "租赁用途|房屋用途") : purpose);
        form.put("leaseStart", date(cleaned, "自\\s*(\\d{4}\\s*年\\s*\\d{1,2}\\s*月\\s*\\d{1,2})"));
        form.put("leaseEnd", date(cleaned, "至\\s*(\\d{4}\\s*年\\s*\\d{1,2}\\s*月\\s*\\d{1,2})"));
        form.put("propertyFee", token(cleaned, "物业管理费(?:人民币)?\\s*([0-9]+(?:\\.[0-9]+)?|[Xx*＊]{1,8})"));
        if (!monthly.isBlank()) {
            form.put("remark", "合同租金标准：" + monthly + (monthly.contains("元") ? "" : " 元/月"));
        }
        if (cleaned.contains("递增")) form.put("rentIncrease", "是");
        if (cleaned.contains("免租") && cleaned.contains("无免租")) form.put("freePeriod", "无");
        return form;
    }

    private Map<String, Object> buildContract(String text, Map<String, Object> form, int versionNo) {
        Map<String, Object> llmContract = llmConfigured() ? contractByLlm(text, form, versionNo) : null;
        return finishContract(llmContract != null ? llmContract : contractByRules(text, form), form, versionNo);
    }

    private Map<String, Object> finishContract(Map<String, Object> contract, Map<String, Object> form, int versionNo) {
        contract.put("documentType", "资产租赁");
        contract.put("purpose", "供下一步大模型判断是否符合租赁规则");
        contract.put("versionNo", versionNo);
        applyFieldRules(contract, form);
        return contract;
    }

    private Map<String, Object> contractByRules(String text, Map<String, Object> form) {
        List<Map<String, Object>> fields = new ArrayList<>();
        for (Map.Entry<String, String> entry : FIELD_LABELS.entrySet()) {
            Object value = form.get(entry.getKey());
            if (value == null || String.valueOf(value).isBlank() || "[]".equals(String.valueOf(value))) continue;
            fields.add(fieldRow(entry.getKey(), entry.getValue(), value));
        }
        addPartyField(fields, form, "partiesA", "甲方", FIELD_RULES.get("partiesA"));
        addPartyField(fields, form, "partiesB", "乙方", FIELD_RULES.get("partiesB"));
        List<Map<String, Object>> extras = new ArrayList<>();
        extra(extras, text, "转租", "转租", "判断是否允许擅自转租；擅自转租不符合不得转租的规则");
        extra(extras, text, "违约", "违约责任", "判断违约金、解除条件和损失承担是否满足租赁规则对违约责任的要求");
        extra(extras, text, "递增", "租金调整", "判断租金调整的时间和幅度是否使租金低于指导价或评估底价");
        extra(extras, text, "免租", "免租期", "判断免租期是否变相使实际租金低于底价，或超过允许期限");
        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("source", "RULE");
        contract.put("fields", fields);
        contract.put("extras", extras);
        return contract;
    }

    private Map<String, Object> contractByLlm(String text, Map<String, Object> form, int versionNo) {
        try {
            String system = "你是租赁审核契约生成器。只输出一个 JSON 对象，不要 Markdown。"
                    + "这份 JSON 会交给下一步大模型，用来判断单据是否符合租赁规则。"
                    + "rule 写要判断的规则，例如租期是否超限、租金是否低于指导价、用途是否擅自改变。"
                    + "不要写核对表单是否与合同原文一致，不要写审核结论。";
            String user = "最新版本号：" + versionNo + "。最新表单：" + om.writeValueAsString(form)
                    + "\n\n输出 {\"fields\":[{\"key\":\"\",\"label\":\"\",\"value\":\"\",\"rule\":\"\"}],"
                    + "\"extras\":[{\"title\":\"\",\"rule\":\"\",\"clause\":\"\"}]}。"
                    + "fields 使用最新表单里已有值的字段，value 必须是表单里的值。extras 是表单字段之外、仍要按规则判断的合同事项，clause 摘合同原句。\n\n"
                    + limit(text);
            String raw = llm.chat("lease_audit_contract", system, user);
            if (raw == null || raw.startsWith("[LLM_UNAVAILABLE]")) return null;
            JsonNode root = parse(raw);
            if (root == null || !root.has("fields")) return null;
            Map<String, Object> contract = om.convertValue(root, Map.class);
            contract.put("source", "LLM");
            if (!contract.containsKey("extras")) contract.put("extras", List.of());
            return contract;
        } catch (Exception ex) {
            return null;
        }
    }

    /** 字段上的判断规则以规则目录为准，避免写成核对原文。 */
    private void applyFieldRules(Map<String, Object> contract, Map<String, Object> form) {
        Object raw = contract.get("fields");
        if (!(raw instanceof List<?> rows)) return;
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> field = (Map<String, Object>) row;
            String key = field.get("key") == null ? "" : String.valueOf(field.get("key"));
            String rule = FIELD_RULES.get(key);
            if (rule != null) {
                field.put("rule", rule);
            } else if (field.get("rule") == null && field.get("point") != null) {
                field.put("rule", field.get("point"));
            }
            field.remove("point");
            if ((field.get("value") == null || String.valueOf(field.get("value")).isBlank()) && form.containsKey(key)) {
                field.put("value", form.get(key));
            }
        }
    }

    private static void addPartyField(List<Map<String, Object>> fields, Map<String, Object> form,
                                      String key, String label, String rule) {
        Object value = form.get(key);
        if (!(value instanceof List<?> list) || list.isEmpty()) return;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", key);
        row.put("label", label);
        row.put("value", value);
        row.put("rule", rule);
        fields.add(row);
    }

    private static Map<String, Object> fieldRow(String key, String label, Object value) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", key);
        row.put("label", label);
        row.put("value", value);
        row.put("rule", FIELD_RULES.getOrDefault(key, "判断该字段是否符合资产租赁规则"));
        return row;
    }

    private static void extra(List<Map<String, Object>> extras, String text, String keyword, String title, String rule) {
        if (text == null || text.isBlank()) return;
        int at = text.indexOf(keyword);
        if (at < 0) return;
        int start = Math.max(0, at - 24);
        int end = Math.min(text.length(), at + 96);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("title", title);
        row.put("rule", rule);
        row.put("clause", text.substring(start, end).replace('\n', ' ').replaceAll("\\s+", " ").trim());
        extras.add(row);
    }

    private String contractText(long id) {
        BizDocumentFile file = latestContract(id);
        if (file == null) return "";
        byte[] bytes = documents.bytesOf(file);
        if (bytes == null || bytes.length == 0) return "";
        List<String> notes = new ArrayList<>();
        List<AttachmentExtractionService.Document> parsed = extraction.parseAll(
                List.of(new AttachmentExtractionService.Source(file.getFileName(), bytes)), notes);
        return parsed.isEmpty() ? "" : parsed.get(0).text();
    }

    private Map<String, Object> readForm(String raw) {
        if (raw == null || raw.isBlank()) return blankForm();
        try {
            JsonNode node = om.readTree(raw);
            if (!node.isObject()) return blankForm();
            Map<String, Object> form = blankForm();
            node.fields().forEachRemaining(entry -> form.put(entry.getKey(), om.convertValue(entry.getValue(), Object.class)));
            return form;
        } catch (Exception ex) {
            return blankForm();
        }
    }

    private boolean llmConfigured() {
        try {
            return llm.isConfigured();
        } catch (Exception ex) {
            return false;
        }
    }

    private String writeContract(Map<String, Object> contract) {
        try {
            return om.writeValueAsString(contract);
        } catch (Exception ex) {
            throw new IllegalStateException("审核契约无法保存");
        }
    }

    private JsonNode parse(String raw) {
        String text = raw.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return om.readTree(text.substring(start, end + 1));
        } catch (Exception ex) {
            return null;
        }
    }

    private static String limit(String text) {
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        return normalized.length() <= MAX_CHARS ? normalized : normalized.substring(0, MAX_CHARS);
    }

    /** 标签同一行冒号后的值；该行为空时取下一行。 */
    private static String labelValue(String text, String labels) {
        Matcher matcher = Pattern.compile("(?:^|\\n)\\s*(?:" + labels + ")[^\\n：:]{0,12}[:：]?\\s*([^\\n]*)")
                .matcher(text);
        if (!matcher.find()) return "";
        String same = cleanToken(matcher.group(1));
        if (!same.isBlank()) return same;
        int from = matcher.end();
        Matcher next = Pattern.compile("\\n\\s*([^\\n]{1,80})").matcher(text.substring(from));
        return next.find() ? cleanToken(next.group(1)) : "";
    }

    private static String cleanToken(String value) {
        if (value == null) return "";
        String text = value.replace("|", " ").replaceAll("\\s+", " ").trim();
        if (text.startsWith("：") || text.startsWith(":")) text = text.substring(1).trim();
        return text.length() > 80 ? text.substring(0, 80) : text;
    }

    private static String first(String text, String pattern) {
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        if (!matcher.find()) return "";
        return matcher.group(1).trim();
    }

    private static String token(String text, String pattern) {
        return first(text, pattern);
    }

    private static Object number(String text, String pattern) {
        String value = first(text, pattern);
        if (value.isBlank()) return null;
        try {
            return value.contains(".") ? Double.valueOf(value) : Long.valueOf(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String date(String text, String pattern) {
        String value = first(text, pattern);
        if (value.isBlank()) return "";
        Matcher matcher = Pattern.compile("(\\d{4})\\s*[年\\-]\\s*(\\d{1,2})\\s*[月\\-]\\s*(\\d{1,2})").matcher(value);
        if (!matcher.find()) return "";
        return matcher.group(1) + "-" + pad(matcher.group(2)) + "-" + pad(matcher.group(3));
    }

    private static String pad(String value) {
        return value.length() == 1 ? "0" + value : value;
    }

    private static Map<String, Object> party(String type, String name, String credit) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("partyType", type);
        row.put("name", name);
        row.put("creditCode", credit == null ? "" : credit);
        row.put("principal", "");
        row.put("phone", "");
        return row;
    }

    static Map<String, Object> blankForm() {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("tradeType", "物业租赁");
        form.put("applyDate", "");
        form.put("onExchange", "");
        form.put("leaseTradeMethod", "");
        form.put("subleaseSupport", "");
        form.put("partiesA", List.of());
        form.put("partiesB", List.of());
        form.put("partiesC", List.of());
        form.put("contractNo", "");
        form.put("signType", "");
        form.put("propertyPick", "手动输入");
        form.put("propertyName", "");
        form.put("tenantAddress", "");
        form.put("leaseArea", null);
        form.put("ownership", "");
        form.put("guidePrice", null);
        form.put("rentType", "");
        form.put("splitUnitPrice", "");
        form.put("leaseStart", "");
        form.put("leaseEnd", "");
        form.put("rentIncrease", "");
        form.put("freePeriod", "");
        form.put("deposit", null);
        form.put("purpose", "");
        form.put("waterFee", null);
        form.put("electricFee", null);
        form.put("gasFee", null);
        form.put("propertyFee", null);
        form.put("otherFee", "");
        form.put("remark", "");
        return form;
    }

    private static final Map<String, String> FIELD_LABELS = new LinkedHashMap<>();

    static {
        FIELD_LABELS.put("tradeType", "交易类型");
        FIELD_LABELS.put("applyDate", "申请日期");
        FIELD_LABELS.put("onExchange", "是否上交易平台");
        FIELD_LABELS.put("leaseTradeMethod", "交易方式");
        FIELD_LABELS.put("subleaseSupport", "转租分租例外证明");
        FIELD_LABELS.put("contractNo", "合同编号");
        FIELD_LABELS.put("signType", "签约类型");
        FIELD_LABELS.put("propertyName", "物业名称");
        FIELD_LABELS.put("tenantAddress", "承租方通讯地址");
        FIELD_LABELS.put("leaseArea", "出租面积");
        FIELD_LABELS.put("ownership", "房屋权属情况");
        FIELD_LABELS.put("guidePrice", "指导价");
        FIELD_LABELS.put("rentType", "租金类型");
        FIELD_LABELS.put("splitUnitPrice", "是否拆分租金单价");
        FIELD_LABELS.put("leaseStart", "租赁起始日期");
        FIELD_LABELS.put("leaseEnd", "租赁截止日期");
        FIELD_LABELS.put("rentIncrease", "租金单价是否递增");
        FIELD_LABELS.put("freePeriod", "免租期限");
        FIELD_LABELS.put("deposit", "押金金额");
        FIELD_LABELS.put("purpose", "房屋租赁用途");
    }

    private static final Map<String, String> FIELD_RULES = new LinkedHashMap<>();

    static {
        FIELD_RULES.put("tradeType", "判断是否属于资产租赁，交易类型与单据类型是否一致");
        FIELD_RULES.put("applyDate", "判断申请是否发生在签约之前，日期是否齐全");
        FIELD_RULES.put("onExchange", "判断应否进场交易；不进场的，判断是否属于未达规模等免进场情形");
        FIELD_RULES.put("leaseTradeMethod", "判断实际采用的交易方式是否符合规定（与合格意向承租人数量及适用情形匹配）");
        FIELD_RULES.put("subleaseSupport", "判断同意承租人转租、分租是否属于合法例外：核对是否符合允许转租、分租的适用情形并已提供相应证明材料");
        FIELD_RULES.put("contractNo", "判断合同编号是否齐全，能否对应到这份合同");
        FIELD_RULES.put("signType", "判断新签或续签是否履行了对应的审批和决策");
        FIELD_RULES.put("propertyName", "判断出租标的是否具体，是否属于可以出租的资产");
        FIELD_RULES.put("tenantAddress", "判断承租方是否可识别，主体信息是否齐全");
        FIELD_RULES.put("leaseArea", "判断出租面积是否超出权属面积");
        FIELD_RULES.put("ownership", "判断权属是否清晰，有无查封、争议或未经共有人同意");
        FIELD_RULES.put("guidePrice", "判断实际租金是否低于指导价或评估底价");
        FIELD_RULES.put("rentType", "判断租金计价方式是否符合规定，其他类租金是否有合法依据");
        FIELD_RULES.put("splitUnitPrice", "判断拆分后的租金合计是否仍不低于底价");
        FIELD_RULES.put("leaseStart", "判断起租日是否明确，并与截止日期一起计算租期");
        FIELD_RULES.put("leaseEnd", "判断单次租期是否超过规定上限，超过的须重新评估并报批");
        FIELD_RULES.put("rentIncrease", "判断租金调整的时间和幅度是否明确，有无使租金低于底价");
        FIELD_RULES.put("freePeriod", "判断免租期是否变相使实际租金低于底价，或超过允许期限");
        FIELD_RULES.put("deposit", "判断押金的收取和退还条件是否符合租赁规则");
        FIELD_RULES.put("purpose", "判断租赁用途是否擅自改变房屋用途或超出允许范围");
        FIELD_RULES.put("partiesA", "判断出租方是否为权属人，主体信息是否足以识别");
        FIELD_RULES.put("partiesB", "判断承租方资格和身份信息是否符合承租条件");
    }
}
