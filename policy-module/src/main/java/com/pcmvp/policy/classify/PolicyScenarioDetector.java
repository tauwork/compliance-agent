package com.pcmvp.policy.classify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.model.ClauseUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 政策/条款业务域识别。
 *
 * <p>先用标题、章节路径和关键词做确定性判断；只有“综合政策/无法判断”时才调用 LLM 细化。
 * LLM 只允许返回 lease/asset/guarantee/general，不能自造场景。
 */
@Component
public class PolicyScenarioDetector {

    private static final Logger log = LoggerFactory.getLogger(PolicyScenarioDetector.class);

    public static final String LEASE = "lease";
    public static final String ASSET = "asset";
    public static final String GUARANTEE = "guarantee";
    public static final String GENERAL = "general";

    private static final List<String> DOMAINS = List.of(LEASE, ASSET, GUARANTEE, GENERAL);

    private static final Map<String, List<String>> KEYWORDS = Map.of(
            LEASE, List.of("租赁", "出租", "租金", "租期", "押金", "欠租", "续租", "招租", "承租", "转租"),
            ASSET, List.of("处置", "转让", "报废", "置换", "核销", "评估", "挂牌", "成交",
                    "账面价值", "产权变动", "出资注入", "无偿划转", "对外捐赠"),
            GUARANTEE, List.of("担保", "反担保", "担保余额", "被担保", "净资产")
    );

    private static final List<String> GENERAL_HINTS = List.of(
            "总则", "规划", "购置", "接收", "产权", "调配", "安全管理", "使用管理",
            "监督管理", "职责", "附则", "解释", "施行");

    private final ObjectMapper om;
    private final ObjectProvider<DeepSeekClient> llmProvider;

    public PolicyScenarioDetector(ObjectMapper om, ObjectProvider<DeepSeekClient> llmProvider) {
        this.om = om;
        this.llmProvider = llmProvider;
    }

    public record ClauseInput(String ref, String clauseNo, String title, String content, String path) {
    }

    public record Assignment(String ref, String domain, double confidence, String evidence) {
    }

    public record Detection(
            String policyType,
            List<String> primaryDomains,
            Map<String, Integer> domainStats,
            Map<String, Assignment> assignments,
            double confidence,
            String source,
            List<String> warnings
    ) {
        public static Detection empty() {
            return new Detection("unknown", List.of(), Map.of(), Map.of(), 0, "rule",
                    List.of("没有可分类的条款"));
        }
    }

    public static List<ClauseInput> fromUnits(List<ClauseUnit> units) {
        List<ClauseInput> out = new ArrayList<>();
        if (units == null) return out;
        int i = 0;
        for (ClauseUnit u : units) {
            i++;
            out.add(new ClauseInput("C" + i, u.clauseNo(), u.title(), u.content(), u.path()));
        }
        return out;
    }

    public static List<ClauseInput> fromClauses(List<Clause> clauses) {
        List<ClauseInput> out = new ArrayList<>();
        if (clauses == null) return out;
        int i = 0;
        for (Clause c : clauses) {
            i++;
            out.add(new ClauseInput("C" + i, c.getClauseNo(), c.getTitle(), c.getContent(), c.getPath()));
        }
        return out;
    }

    /** 导入预览使用：纯确定性，不等待 LLM。 */
    public Detection detect(String title, List<ClauseInput> clauses) {
        if (clauses == null || clauses.isEmpty()) {
            return Detection.empty();
        }
        String titleDomain = detectTitleDomain(title);
        Map<String, Assignment> assignments = new LinkedHashMap<>();
        Map<String, Integer> stats = new LinkedHashMap<>();
        double confidenceSum = 0;

        for (ClauseInput c : clauses) {
            Map<String, Integer> scores = score(c.path(), c.title(), c.content());
            String domain = bestDomain(scores);
            int best = scores.getOrDefault(domain, 0);
            if (best == 0) {
                domain = titleDomain == null ? GENERAL : titleDomain;
            } else if (GENERAL.equals(domain) && titleDomain != null) {
                // 标题已经明确是某一业务政策时，条款里的“总则/职责”等通用词不应把它压成 general
                domain = titleDomain;
            }
            double confidence = best == 0 ? (titleDomain == null ? 0.45 : 0.55)
                    : Math.min(0.95, 0.55 + best * 0.04);
            String evidence = best == 0
                    ? (titleDomain == null ? "无明确关键词，归为 general" : "继承标题业务域：" + titleDomain)
                    : "命中关键词/章节：" + domain;
            assignments.put(c.ref(), new Assignment(c.ref(), domain, confidence, evidence));
            stats.merge(domain, 1, Integer::sum);
            confidenceSum += confidence;
        }

        List<String> primary = primaryDomains(stats);
        String policyType = policyType(stats, primary, titleDomain);
        List<String> warnings = new ArrayList<>();
        if (policyType.equals("composite")) {
            warnings.add("检测到综合政策：" + String.join(" + ", primary));
        } else if (policyType.equals("unknown")) {
            warnings.add("未识别到明确业务域，建议归入待归类");
        }

        return new Detection(policyType, primary, stats, assignments,
                round(confidenceSum / Math.max(1, clauses.size())), "rule", warnings);
    }

    /**
     * 拆解阶段使用：先确定性判断，综合/无法判断时再让 LLM 细化条款业务域。
     * LLM 失败时保留确定性结果，不阻塞拆解。
     */
    public Detection detectWithLlm(String title, List<ClauseInput> clauses) {
        Detection base = detect(title, clauses);
        if (clauses == null || clauses.isEmpty()) {
            return base;
        }
        if (!base.policyType().equals("composite") && !base.policyType().equals("unknown")) {
            return base;
        }
        DeepSeekClient llm = llmProvider.getIfAvailable();
        if (llm == null || !llm.isConfigured()) {
            return base;
        }
        try {
            String prompt = classificationPrompt(title, clauses);
            String response = llm.chat("scenario-classify",
                    "你是国资监管政策分类专家，只输出严格 JSON，不要 markdown。", prompt);
            if (response == null || response.startsWith("[LLM_UNAVAILABLE]")) {
                return base;
            }
            JsonNode root = parseObject(response);
            if (root == null) {
                return base;
            }
            Map<String, String> llmDomains = new LinkedHashMap<>();
            for (JsonNode n : root.path("clauses")) {
                String ref = n.path("clauseRef").asText("");
                JsonNode domains = n.path("domains");
                String domain = GENERAL;
                if (domains.isArray()) {
                    for (JsonNode d : domains) {
                        String candidate = normalizeDomain(d.asText(""));
                        if (candidate != null && !candidate.equals(GENERAL)) {
                            domain = candidate;
                            break;
                        }
                    }
                }
                if (!ref.isBlank()) {
                    llmDomains.put(ref, domain);
                }
            }
            if (llmDomains.isEmpty()) {
                return base;
            }
            Map<String, Assignment> assignments = new LinkedHashMap<>(base.assignments());
            Map<String, Integer> stats = new LinkedHashMap<>();
            double confidenceSum = 0;
            for (ClauseInput c : clauses) {
                String domain = llmDomains.getOrDefault(c.ref(),
                        assignments.containsKey(c.ref()) ? assignments.get(c.ref()).domain() : GENERAL);
                assignments.put(c.ref(), new Assignment(c.ref(), domain, 0.85, "LLM 条款域分类"));
                stats.merge(domain, 1, Integer::sum);
                confidenceSum += 0.85;
            }
            List<String> primary = primaryDomains(stats);
            String policyType = policyType(stats, primary, detectTitleDomain(title));
            List<String> warnings = new ArrayList<>(base.warnings());
            warnings.removeIf(w -> w.startsWith("检测到综合政策") || w.startsWith("未识别到明确业务域"));
            if ("composite".equals(policyType)) {
                warnings.add("LLM 检测到综合政策：" + String.join(" + ", primary));
            }
            return new Detection(policyType, primary, stats, assignments,
                    round(confidenceSum / clauses.size()), "llm", warnings);
        } catch (Exception e) {
            log.warn("scenario llm classify failed title={} reason={}", title, e.toString());
            return base;
        }
    }

    private String classificationPrompt(String title, List<ClauseInput> clauses) {
        StringBuilder sb = new StringBuilder();
        sb.append("判断以下政策是单一业务政策还是综合政策，并为每个条款标注业务域。\n");
        sb.append("允许业务域：lease(出租/租赁), asset(处置/转让/评估/挂牌), guarantee(担保/反担保), general(职责/规划/购置/接收/产权/监督/附则)。\n");
        sb.append("规则：章节标题优先；一个条款只能选一个主业务域；无法判断用 general；不要遗漏条款。\n");
        sb.append("只输出 JSON，不要 markdown。\n");
        sb.append("输出格式：{\"policyType\":\"single|composite\",\"primaryDomains\":[\"lease\"],");
        sb.append("\"clauses\":[{\"clauseRef\":\"C1\",\"domains\":[\"general\"],\"confidence\":0.9,\"evidence\":\"...\"}]}\n");
        sb.append("政策标题：").append(title == null ? "" : title).append('\n');
        for (ClauseInput c : clauses) {
            sb.append('[').append(c.ref()).append("] ");
            if (c.path() != null && !c.path().isBlank()) {
                sb.append(c.path()).append(" / ");
            }
            sb.append(c.clauseNo()).append(' ');
            if (c.title() != null && !c.title().isBlank()) {
                sb.append("（").append(c.title()).append("） ");
            }
            String content = c.content() == null ? "" : c.content();
            sb.append(content, 0, Math.min(content.length(), 500)).append('\n');
        }
        return sb.toString();
    }

    private JsonNode parseObject(String raw) {
        int a = raw.indexOf('{');
        int b = raw.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        try {
            return om.readTree(raw.substring(a, b + 1));
        } catch (Exception e) {
            log.warn("scenario llm json parse failed length={}", raw.length());
            return null;
        }
    }

    private static Map<String, Integer> score(String path, String title, String content) {
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (String domain : DOMAINS) {
            scores.put(domain, 0);
        }
        String p = path == null ? "" : path;
        String t = title == null ? "" : title;
        String c = content == null ? "" : content;

        for (Map.Entry<String, List<String>> e : KEYWORDS.entrySet()) {
            int s = scores.get(e.getKey());
            for (String keyword : e.getValue()) {
                if (p.contains(keyword)) s += 6;
                if (t.contains(keyword)) s += 4;
                s += Math.min(3, occurrences(c, keyword));
            }
            scores.put(e.getKey(), s);
        }
        int general = 0;
        for (String keyword : GENERAL_HINTS) {
            if (p.contains(keyword)) general += 3;
            if (t.contains(keyword)) general += 2;
            general += Math.min(2, occurrences(c, keyword));
        }
        scores.put(GENERAL, general);
        return scores;
    }

    private static int occurrences(String text, String keyword) {
        if (text == null || text.isEmpty() || keyword == null || keyword.isEmpty()) return 0;
        int n = 0;
        int from = 0;
        while ((from = text.indexOf(keyword, from)) >= 0) {
            n++;
            from += keyword.length();
        }
        return n;
    }

    private static String bestDomain(Map<String, Integer> scores) {
        return scores.entrySet().stream()
                .max(Map.Entry.<String, Integer>comparingByValue()
                        .thenComparing(e -> !GENERAL.equals(e.getKey())))
                .map(Map.Entry::getKey).orElse(GENERAL);
    }

    private static List<String> primaryDomains(Map<String, Integer> stats) {
        return stats.entrySet().stream()
                .filter(e -> !GENERAL.equals(e.getKey()) && e.getValue() > 0)
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .map(Map.Entry::getKey)
                .toList();
    }

    private static String policyType(Map<String, Integer> stats, List<String> primary, String titleDomain) {
        int total = stats.values().stream().mapToInt(Integer::intValue).sum();
        int nonGeneral = stats.entrySet().stream()
                .filter(e -> !GENERAL.equals(e.getKey()))
                .mapToInt(Map.Entry::getValue).sum();
        boolean eachDomainHasEnoughClauses = total < 8
                || primary.stream().allMatch(d -> stats.getOrDefault(d, 0) >= 2);
        if (primary.size() >= 2
                && nonGeneral >= Math.max(2, (int) Math.ceil(total * 0.15))
                && eachDomainHasEnoughClauses) {
            return "composite";
        }
        if (primary.size() == 1
                && (primary.get(0).equals(titleDomain)
                || nonGeneral >= (int) Math.ceil(total * 0.3))) {
            return "single";
        }
        return "unknown";
    }

    private static String detectTitleDomain(String title) {
        if (title == null) return null;
        String t = title.replaceAll("\\s+", "");
        if (t.contains("担保")) return GUARANTEE;
        if (t.contains("租赁") || t.contains("出租")) return LEASE;
        if (t.contains("处置") || t.contains("转让") || t.contains("报废")) return ASSET;
        return null;
    }

    private static String normalizeDomain(String raw) {
        if (raw == null) return null;
        String d = raw.trim().toLowerCase(Locale.ROOT);
        return DOMAINS.contains(d) ? d : null;
    }

    private static double round(double v) {
        return Math.round(v * 100d) / 100d;
    }

    /** 便于 UI 展示：把业务域转成中文。 */
    public static String label(String domain) {
        return switch (domain == null ? "" : domain) {
            case LEASE -> "租赁";
            case ASSET -> "资产处置";
            case GUARANTEE -> "对外担保";
            case GENERAL -> "综合管理";
            default -> domain;
        };
    }
}
