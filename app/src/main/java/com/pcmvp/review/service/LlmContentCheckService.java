package com.pcmvp.review.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.review.ContentCheckService;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.structure.semantic.DocumentKind;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import com.pcmvp.rule.domain.Rule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内容核查：把文件文本和待核查内容交给模型逐项判断，再用原文校验它的结论。
 * <p>「已写明」必须给出能在文件里找到的原文，否则降为无法判断；模型不可用、返回不全或格式不对时一律无法判断。
 */
@Service
public class LlmContentCheckService implements ContentCheckService {

    private static final Logger log = LoggerFactory.getLogger(LlmContentCheckService.class);
    /** 每次交给模型的字符数；长文件分段判断，全部段落都没有才确认未写明。 */
    private static final int CHUNK_CHARS = 12000;
    private static final int MAX_CHUNKS = 4;
    private static final int MAX_FILES_PER_KIND = 4;

    private final DeepSeekClient llm;
    private final SemanticLexiconRegistry lexicon;
    private final ObjectMapper om = new ObjectMapper();

    public LlmContentCheckService(DeepSeekClient llm, SemanticLexiconRegistry lexicon) {
        this.llm = llm;
        this.lexicon = lexicon;
    }

    /** 一条待核查要求：规则编码和应当写明的内容。 */
    private record Requirement(String code, String content) {
    }

    /** 某份文件某一段给出的结论。 */
    private record Outcome(String status, String quote, String note) {
    }

    @Override
    public Map<String, Check> check(List<Rule> rules, List<SourceDocument> documents) {
        Map<String, Check> out = new LinkedHashMap<>();
        if (rules == null || rules.isEmpty()) {
            return out;
        }
        Map<String, List<Rule>> byDocument = new LinkedHashMap<>();
        for (Rule rule : rules) {
            String document = fieldOf(rule);
            if (document.isEmpty() || valueOf(rule).isEmpty()) {
                out.put(rule.getCode(), new Check(UNKNOWN, "", "规则条件无法读取"));
            } else if (lexicon.lexicon().documentKind(document) == null) {
                out.put(rule.getCode(), new Check(UNKNOWN, "", "文件种类清单里没有「" + document + "」"));
            } else {
                byDocument.computeIfAbsent(document, k -> new ArrayList<>()).add(rule);
            }
        }
        List<SourceDocument> files = documents == null ? List.of() : documents;
        for (Map.Entry<String, List<Rule>> entry : byDocument.entrySet()) {
            String document = entry.getKey();
            List<Requirement> requirements = entry.getValue().stream()
                    .map(rule -> new Requirement(rule.getCode(), valueOf(rule))).toList();
            List<SourceDocument> found = filesOf(lexicon.lexicon().documentKind(document), files);
            Map<String, List<Outcome>> outcomes = judge(found, requirements);
            for (Rule rule : entry.getValue()) {
                out.put(rule.getCode(), conclude(outcomes.getOrDefault(rule.getCode(), List.of()),
                        document, found.isEmpty()));
            }
        }
        return out;
    }

    /** 多份文件、多个段落合并：任一处写明即已写明；有一处确认未写明且没有无法判断的，才是未写明；否则无法判断。 */
    private static Check conclude(List<Outcome> outcomes, String document, boolean noFile) {
        if (noFile) {
            return new Check(UNKNOWN, "", "未提供《" + document + "》");
        }
        boolean missing = false;
        String unknown = null;
        for (Outcome outcome : outcomes) {
            if (FOUND.equals(outcome.status())) {
                return new Check(FOUND, outcome.quote(), "");
            }
            if (MISSING.equals(outcome.status())) {
                missing = true;
            } else if (unknown == null) {
                unknown = outcome.note();
            }
        }
        if (missing && unknown == null) {
            return new Check(MISSING, "", "");
        }
        return new Check(UNKNOWN, "", unknown == null ? "模型没有返回核查结果" : unknown);
    }

    /** 每份文件按段提问，一次提问带上这份文件要核查的全部内容。 */
    private Map<String, List<Outcome>> judge(List<SourceDocument> files, List<Requirement> requirements) {
        Map<String, List<Outcome>> out = new LinkedHashMap<>();
        for (SourceDocument file : files) {
            String text = file.text() == null ? "" : file.text().strip();
            if (text.isEmpty()) {
                putAll(out, requirements, new Outcome(UNKNOWN, "", "文件没有可读文本"));
                continue;
            }
            if (!configured()) {
                putAll(out, requirements, new Outcome(UNKNOWN, "", "未启用核查模型"));
                continue;
            }
            int chunks = 0;
            for (int from = 0; from < text.length() && chunks < MAX_CHUNKS; from += CHUNK_CHARS) {
                String part = text.substring(from, Math.min(text.length(), from + CHUNK_CHARS));
                chunks++;
                Map<Integer, Outcome> answers = ask(file.name(), requirements, part, text);
                for (int i = 0; i < requirements.size(); i++) {
                    Outcome outcome = answers.getOrDefault(i + 1,
                            new Outcome(UNKNOWN, "", "模型没有回答这一项"));
                    out.computeIfAbsent(requirements.get(i).code(), k -> new ArrayList<>()).add(outcome);
                }
            }
            if (text.length() > (long) MAX_CHUNKS * CHUNK_CHARS) {
                putAll(out, requirements, new Outcome(UNKNOWN, "", "文件过长，后面的内容没有核查"));
            }
        }
        return out;
    }

    private static void putAll(Map<String, List<Outcome>> out, List<Requirement> requirements, Outcome outcome) {
        for (Requirement requirement : requirements) {
            out.computeIfAbsent(requirement.code(), k -> new ArrayList<>()).add(outcome);
        }
    }

    private Map<Integer, Outcome> ask(String fileName, List<Requirement> requirements, String part, String whole) {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < requirements.size(); i++) {
            list.append(i + 1).append(". ").append(requirements.get(i).content()).append('\n');
        }
        String system = "你是材料核查员。只输出一个 JSON 数组，不输出解释，不输出 Markdown。"
                + "所有判断必须以给出的文件内容为准，不得使用文件以外的信息。";
        String user = "文件：" + (fileName == null || fileName.isBlank() ? "未命名" : fileName) + "\n"
                + "请逐项判断这段文件内容里是否写明了下面列出的内容。输出一个 JSON 数组，每项对应一个编号：\n"
                + "[{\"id\":1,\"status\":\"FOUND\",\"quote\":\"文件中能证明的原文\"}]\n"
                + "- status 只能取 FOUND、MISSING、UNKNOWN。\n"
                + "- 文件内容里明确写到了这项内容才填 FOUND，并在 quote 里逐字摘录文件中的原文作为依据（不超过 80 字）。\n"
                + "- 读完给出的全部内容、确认没有写到这项内容才填 MISSING。\n"
                + "- 内容不完整、看不清或判断不了时填 UNKNOWN，不要填 MISSING。\n"
                + "待核查内容：\n" + list
                + "文件内容：\n" + part;
        String raw;
        try {
            raw = llm.chat("content_check", system, user);
        } catch (Exception e) {
            log.warn("content check call failed: {}", e.getMessage());
            return Map.of();
        }
        if (raw == null || raw.startsWith("[LLM_UNAVAILABLE]")) {
            return Map.of();
        }
        JsonNode root = parse(raw);
        Map<Integer, Outcome> out = new LinkedHashMap<>();
        if (root == null || !root.isArray()) {
            return out;
        }
        for (JsonNode node : root) {
            String status = node.path("status").asText("").trim().toUpperCase();
            Outcome outcome;
            if (FOUND.equals(status)) {
                String quote = node.path("quote").asText("").trim();
                outcome = quote.isBlank() || !compact(whole).contains(compact(quote))
                        ? new Outcome(UNKNOWN, "", "模型称已写明，但在文件中找不到它给出的原文依据")
                        : new Outcome(FOUND, quote, "");
            } else if (MISSING.equals(status)) {
                outcome = new Outcome(MISSING, "", "");
            } else {
                outcome = new Outcome(UNKNOWN, "", "模型无法判断");
            }
            out.putIfAbsent(node.path("id").asInt(0), outcome);
        }
        return out;
    }

    /**
     * 文件名里出现别名才算这种文件；文件名看不出来时，只认正文第一行的标题里出现别名。
     * 正文中间提到某种文件不算，否则招租方案里写到「租赁合同」就会被当成租赁合同。
     */
    private static List<SourceDocument> filesOf(DocumentKind kind, List<SourceDocument> documents) {
        List<SourceDocument> out = new ArrayList<>();
        for (SourceDocument document : documents) {
            if (kind.matches(document.name())) {
                out.add(document);
            }
        }
        if (!out.isEmpty()) {
            return limit(out);
        }
        for (SourceDocument document : documents) {
            if (kind.matches(titleOf(document.text()))) {
                out.add(document);
            }
        }
        return limit(out);
    }

    private static String titleOf(String text) {
        String head = text == null ? "" : text.strip();
        int lineEnd = head.indexOf('\n');
        String title = lineEnd < 0 ? head : head.substring(0, lineEnd);
        return title.length() > 40 ? title.substring(0, 40) : title;
    }

    private static List<SourceDocument> limit(List<SourceDocument> files) {
        return files.size() > MAX_FILES_PER_KIND ? files.subList(0, MAX_FILES_PER_KIND) : files;
    }

    private String fieldOf(Rule rule) {
        JsonNode dsl = dsl(rule);
        return dsl == null ? "" : dsl.path(0).path("field").asText("");
    }

    private String valueOf(Rule rule) {
        JsonNode dsl = dsl(rule);
        return dsl == null ? "" : dsl.path(0).path("value").asText("").trim();
    }

    private JsonNode dsl(Rule rule) {
        try {
            JsonNode dsl = om.readTree(rule.getDsl());
            return dsl != null && dsl.isArray() && !dsl.isEmpty() ? dsl : null;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean configured() {
        try {
            return llm.isConfigured();
        } catch (Exception e) {
            return false;
        }
    }

    private JsonNode parse(String raw) {
        String s = raw.trim();
        int start = s.indexOf('[');
        int end = s.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return om.readTree(s.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private static String compact(String text) {
        return text.replaceAll("[\\s\\u3000]", "");
    }
}
