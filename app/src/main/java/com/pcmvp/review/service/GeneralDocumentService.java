package com.pcmvp.review.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.BizDocumentFile;
import com.pcmvp.review.mapper.BizDocumentMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 临时单据：根据审核文本和审核附件生成审核契约。
 * 契约交给下一步判断是否符合规则，不代替红、黄、绿结论。
 */
@Service
public class GeneralDocumentService {

    private static final int MAX_CHARS = 16_000;
    private static final Pattern LABELED = Pattern.compile("(?m)^\\s*([\\u4e00-\\u9fa5A-Za-z0-9（）()]{2,16})\\s*[:：]\\s*([^。；;\\n]{1,80})");
    private static final Pattern OBLIGATION = Pattern.compile("应当|不得|必须|禁止|未经|审批|备案|评估|决议");

    private final DocumentReviewService documents;
    private final BizDocumentMapper documentMapper;
    private final AttachmentExtractionService extraction;
    private final DeepSeekClient llm;
    private final ObjectMapper om = new ObjectMapper();

    public GeneralDocumentService(DocumentReviewService documents, BizDocumentMapper documentMapper,
                                  AttachmentExtractionService extraction, DeepSeekClient llm) {
        this.documents = documents;
        this.documentMapper = documentMapper;
        this.extraction = extraction;
        this.llm = llm;
    }

    /** 只处理临时单据。正式单据和资产租赁保持原有契约。 */
    public Map<String, Object> rewriteIfGeneral(long id) {
        BizDocument doc = documentMapper.selectById(id);
        if (doc == null) {
            throw new IllegalArgumentException("单据不存在");
        }
        if (!"process".equals(doc.getStage()) || "lease".equals(doc.getScenario())) {
            return documents.detail(id);
        }
        Map<String, Object> contract = build(doc);
        return documents.replaceLatestContract(id, write(contract));
    }

    private Map<String, Object> build(BizDocument doc) {
        String review = doc.getReviewText() == null ? "" : doc.getReviewText();
        String attachments = attachmentText(doc.getId());
        Map<String, Object> contract = llmConfigured() ? contractByLlm(review, attachments) : null;
        if (contract == null) {
            contract = contractByRules(review, attachments);
        }
        contract.put("documentType", "临时单据");
        contract.put("purpose", "供下一步大模型判断是否符合审核规则");
        contract.put("versionNo", nextVersion(doc.getAuditContract()));
        return contract;
    }

    private Map<String, Object> contractByLlm(String review, String attachments) {
        try {
            String system = "你是审核契约生成器。只输出一个 JSON 对象，不要 Markdown。"
                    + "这份 JSON 会交给下一步大模型，用来判断单据是否符合审核规则。"
                    + "rule 写要判断的规则。不要写审核结论，不要写红、黄、绿。";
            String user = "根据审核文本和附件摘录，输出 {\"fields\":[{\"key\":\"\",\"label\":\"\",\"value\":\"\",\"rule\":\"\"}],"
                    + "\"extras\":[{\"title\":\"\",\"rule\":\"\",\"clause\":\"\"}]}。"
                    + "fields 是文本里已经写明的事项和取值。extras 是仍要判断的义务、禁止或程序，clause 摘原句。\n\n"
                    + "审核文本：\n" + limit(review) + "\n\n附件摘录：\n" + limit(attachments);
            String raw = llm.chat("general_audit_contract", system, user);
            if (raw == null || raw.startsWith("[LLM_UNAVAILABLE]")) return null;
            JsonNode root = parse(raw);
            if (root == null || !root.has("fields")) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> contract = om.convertValue(root, Map.class);
            contract.put("source", "LLM");
            if (!(contract.get("extras") instanceof List<?>)) contract.put("extras", List.of());
            return contract;
        } catch (Exception ex) {
            return null;
        }
    }

    private Map<String, Object> contractByRules(String review, String attachments) {
        List<Map<String, Object>> fields = new ArrayList<>();
        Matcher labeled = LABELED.matcher(review == null ? "" : review);
        int index = 1;
        while (labeled.find() && fields.size() < 12) {
            String label = labeled.group(1).trim();
            String value = labeled.group(2).trim();
            if (label.isBlank() || value.isBlank()) continue;
            fields.add(field("item" + index, label, value, "判断「" + label + "」是否符合审核规则"));
            index++;
        }
        if (fields.isEmpty() && review != null && !review.isBlank()) {
            String value = review.length() <= 240 ? review.trim() : review.trim().substring(0, 240);
            fields.add(field("reviewText", "审核文本", value, "判断审核文本中的事项是否符合所配置审核场景的规则"));
        }
        List<Map<String, Object>> extras = new ArrayList<>();
        collectObligations(extras, review);
        if (attachments != null && !attachments.isBlank()) {
            String clause = attachments.length() <= 180 ? attachments.trim() : attachments.trim().substring(0, 180);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("title", "审核附件");
            row.put("rule", "判断附件材料是否足以支持审核文本中的事项");
            row.put("clause", clause.replace('\n', ' ').replaceAll("\\s+", " ").trim());
            extras.add(row);
        }
        Map<String, Object> contract = new LinkedHashMap<>();
        contract.put("source", "RULE");
        contract.put("fields", fields);
        contract.put("extras", extras);
        return contract;
    }

    private static void collectObligations(List<Map<String, Object>> extras, String text) {
        if (text == null || text.isBlank()) return;
        String[] parts = text.split("[。；;\\n]");
        for (String part : parts) {
            String sentence = part.replaceAll("\\s+", " ").trim();
            if (sentence.length() < 8 || !OBLIGATION.matcher(sentence).find()) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            String title = sentence.replaceAll("[，,].*$", "").trim();
            if (title.length() > 12) title = title.substring(0, 12);
            row.put("title", title.isBlank() ? "审核事项" : title);
            row.put("rule", "判断该事项是否已经满足审核规则");
            row.put("clause", sentence.length() <= 180 ? sentence : sentence.substring(0, 180));
            extras.add(row);
            if (extras.size() >= 8) return;
        }
    }

    private static Map<String, Object> field(String key, String label, String value, String rule) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("key", key);
        row.put("label", label);
        row.put("value", value);
        row.put("rule", rule);
        return row;
    }

    private String attachmentText(long id) {
        List<AttachmentExtractionService.Source> sources = new ArrayList<>();
        for (BizDocumentFile file : documents.filesOf(id)) {
            byte[] bytes = documents.bytesOf(file);
            if (bytes != null && bytes.length > 0) {
                sources.add(new AttachmentExtractionService.Source(file.getFileName(), bytes));
            }
        }
        if (sources.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (AttachmentExtractionService.Document document : extraction.parseAll(sources, new ArrayList<>())) {
            if (document.text() == null || document.text().isBlank()) continue;
            sb.append('【').append(document.name()).append("】\n").append(document.text()).append('\n');
        }
        return sb.toString().trim();
    }

    private int nextVersion(String raw) {
        if (raw == null || raw.isBlank()) return 1;
        try {
            JsonNode node = om.readTree(raw);
            return node.path("versionNo").asInt(0) + 1;
        } catch (Exception ex) {
            return 1;
        }
    }

    private boolean llmConfigured() {
        try {
            return llm.isConfigured();
        } catch (Exception ex) {
            return false;
        }
    }

    private String write(Map<String, Object> contract) {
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
        if (text == null) return "";
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        return normalized.length() <= MAX_CHARS ? normalized : normalized.substring(0, MAX_CHARS);
    }
}
