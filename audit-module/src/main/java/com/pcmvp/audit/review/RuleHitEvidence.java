package com.pcmvp.audit.review;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.service.DroolsEvalService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * decisionView 命中明细翻译层：把 DroolsEvalService.explain 的结构化逐条件对照行
 * 翻译成前端可直接排版、用户看得懂的展示行 {label, opLabel, expected, actual, pass}。
 * 只做文案翻译，不做任何判定——pass 与命中结论同源（同一 matchOne 语义）。
 *
 * <p>字段名与算子文案复用 OpinionComposer 的既有口径（FIELD_LABEL/OP_LABEL/show），
 * 不另起副本。VALUE_LABEL 是最小版过渡期的取值中文标签副本，后续由字段字典
 * （field-guide.yml）单源收口，届时本表删除。
 */
@Service
public class RuleHitEvidence {

    /** 封闭取值域的中文标签（仅展示用，不参与判定）。 */
    private static final Map<String, String> VALUE_LABEL = Map.ofEntries(
            Map.entry("PUBLIC", "公开"),
            Map.entry("NON_PUBLIC", "非公开"),
            Map.entry("LAWFUL", "合法"),
            Map.entry("UNLAWFUL", "不合法"),
            Map.entry("UNVERIFIED", "未核实"),
            Map.entry("R1", "公益/国计民生"),
            Map.entry("R2", "同层级"),
            Map.entry("R3", "下属单位"),
            Map.entry("R4", "6个月以内"),
            Map.entry("R5", "涉密"),
            Map.entry("R6", "政府同意"),
            Map.entry("UNSPECIFIED", "未指明"),
            Map.entry("GENERAL", "普通行政事业单位"),
            Map.entry("INST_PUBLIC", "非参公事业单位"),
            Map.entry("UNHOOKED", "未脱钩经营实体"),
            Map.entry("INST_ENTERPRISE", "事业单位出资企业"),
            Map.entry("OFFICE", "办公"),
            Map.entry("COMMERCIAL", "商业"),
            Map.entry("RESIDENTIAL", "住宅"),
            Map.entry("NONE", "未上平台"),
            Map.entry("THIRD_PARTY", "第三方平台"),
            Map.entry("SZ_PUBLIC", "市公共资源交易平台"),
            Map.entry("DISTRICT_SYSTEM", "区监管系统"),
            Map.entry("GUIDE", "指导价"),
            Map.entry("APPRAISAL", "评估价"),
            Map.entry("LAST_CONTRACT", "上期合同"),
            Map.entry("COMPLETE", "已齐备"),
            Map.entry("MISSING", "缺失"));

    private final DroolsEvalService eval;

    public RuleHitEvidence(DroolsEvalService eval) {
        this.eval = eval;
    }

    /** 命中规则的逐条件展示行。explain 返回空（DSL 缺失/解析失败）则空列表，前端不展开。 */
    public List<Map<String, Object>> rowsFor(Rule rule, Map<String, Object> fact) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> raw : eval.explain(rule, fact)) {
            out.add(render(raw));
        }
        return out;
    }

    /**
     * 命中规则的违规内容：把命中条件还原成表单取值/业务语言原因，并收集合同原文摘录。
     * contractEvidence 为附件抽取返回的字段名/材料内容 → 合同原文依据；没有原文摘录时仅保留业务原因。
     */
    public Map<String, Object> violationFor(Rule rule, Map<String, Object> fact,
                                            Map<String, String> contractEvidence) {
        if (rule == null) return null;
        List<Map<String, Object>> raw = eval.explain(rule, fact);
        if (raw.isEmpty()) return null;
        List<String> parts = new ArrayList<>();
        List<String> quotes = new ArrayList<>();
        for (Map<String, Object> row : raw) {
            String field = String.valueOf(row.get("field"));
            String op = String.valueOf(row.get("op"));
            if ("declaration_material".equals(field)) {
                String material = row.get("value") == null ? "" : String.valueOf(row.get("value")).trim();
                if ("submitted".equals(op)) {
                    parts.add("材料「" + material + "」未提交");
                } else if ("stated".equals(op)) {
                    String content = row.get("content") == null ? "" : String.valueOf(row.get("content")).trim();
                    parts.add("材料「" + material + "」未写明「" + content + "」");
                    addQuote(quotes, contractEvidence, material + "｜" + content);
                }
                continue;
            }
            parts.add(fieldClause(field, op, row));
            addQuote(quotes, contractEvidence, field);
            if ("lt_field".equals(op)) {
                addQuote(quotes, contractEvidence, String.valueOf(row.get("value")));
            }
        }
        if (parts.isEmpty()) return null;
        String name = nonBlank(rule.getName()) ? rule.getName().trim() : rule.getCode();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("contractQuotes", quotes);
        out.put("reason", "命中规则「" + (name == null ? "" : name) + "」：表单中" + String.join("、", parts) + "。");
        return out;
    }

    private static String fieldClause(String field, String op, Map<String, Object> row) {
        String label = OpinionComposer.label(field);
        Object actual = row.get("actual");
        if ("lt_field".equals(op)) {
            String other = String.valueOf(row.get("value"));
            return label + "为「" + businessValue(field, actual) + "」（" + OpinionComposer.label(other)
                    + "为「" + businessValue(other, row.get("actualOther")) + "」）";
        }
        return label + "为「" + businessValue(field, actual) + "」";
    }

    /** 业务语言取值：枚举去编码只留中文语义，布尔是/否，数值去掉无意义小数位。 */
    private static String businessValue(String field, Object value) {
        if (value == null || "".equals(value)) return "未填";
        if (value instanceof Boolean b) return b ? "是" : "否";
        String raw = String.valueOf(value);
        String label = VALUE_LABEL.get(raw);
        if (label != null) return label;
        String shown = OpinionComposer.show(field, value);
        if (shown != null && !shown.equals(raw)) return shown;
        if (raw.endsWith(".0")) return raw.substring(0, raw.length() - 2);
        return raw;
    }

    private static void addQuote(List<String> quotes, Map<String, String> contractEvidence, String key) {
        if (contractEvidence == null || key == null || key.isBlank()) return;
        String quote = contractEvidence.get(key);
        if (quote == null || quote.isBlank()) return;
        String trimmed = quote.trim();
        if (!trimmed.isEmpty() && !quotes.contains(trimmed)) quotes.add(trimmed);
    }

    private static boolean nonBlank(String value) {
        return value != null && !value.isBlank();
    }

    private Map<String, Object> render(Map<String, Object> raw) {
        String op = String.valueOf(raw.get("op"));
        Object value = raw.get("value");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("pass", Boolean.TRUE.equals(raw.get("pass")));
        if ("submitted".equals(op) || "stated".equals(op)) {
            String name = value == null ? "" : String.valueOf(value).trim();
            row.put("label", "材料「" + name + "」");
            if ("submitted".equals(op)) {
                row.put("opLabel", "提交状态");
                row.put("expected", "已提交");
                row.put("actual", triState(raw.get("actual"), "已提交", "未提交"));
            } else {
                String content = String.valueOf(raw.getOrDefault("content", ""));
                row.put("opLabel", "内容核对");
                row.put("expected", "写明「" + content + "」");
                row.put("actual", triState(raw.get("actual"), "已写明", "未写明"));
            }
            return row;
        }
        String field = String.valueOf(raw.get("field"));
        row.put("label", OpinionComposer.label(field));
        row.put("opLabel", OpinionComposer.OP_LABEL.getOrDefault(op, op));
        if ("lt_field".equals(op)) {
            String other = String.valueOf(value);
            row.put("expected", OpinionComposer.label(other) + "（"
                    + showVal(other, raw.get("actualOther")) + "）");
            row.put("actual", showVal(field, raw.get("actual")));
        } else if ("in".equals(op) || "not_in".equals(op)) {
            List<?> vals = value instanceof List<?> list ? list : List.of();
            String joined = vals.stream().map(v -> showVal(field, v))
                    .reduce((a, b) -> a + " / " + b).orElse("");
            row.put("expected", "not_in".equals(op) ? "不属于 " + joined : joined + " 之一");
            row.put("actual", showVal(field, raw.get("actual")));
        } else {
            row.put("expected", showVal(field, value));
            row.put("actual", showVal(field, raw.get("actual")));
        }
        return row;
    }

    /** 取值展示：枚举附中文标签，其余走 OpinionComposer.show 口径（布尔是/否、空未填）。 */
    private static String showVal(String field, Object value) {
        if (value == null || "".equals(value)) {
            return OpinionComposer.show(field, value);
        }
        String s = String.valueOf(value);
        String label = VALUE_LABEL.get(s);
        return label == null ? s : s + "（" + label + "）";
    }

    private static String triState(Object actual, String yes, String no) {
        if (Boolean.TRUE.equals(actual)) {
            return yes;
        }
        return Boolean.FALSE.equals(actual) ? no : "未核对";
    }
}
