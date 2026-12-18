package com.pcmvp.rule.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 规则合并键：只从规则自身字段、DSL 和条款标题推导，不读取政策名、文号、条款号或具体阈值。
 *
 * <p>mergeKey 表示“同一义务”，不区分公共/公司；tier 与归属主体单独存放。
 * 同一 mergeKey 下的不同条件维度是分支，用户侧按 mergeKey 聚合。
 */
public final class RuleMergeKey {

    public static final String PUBLIC = "PUBLIC";
    public static final String COMPANY = "COMPANY";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 主体/路径类字段：参与 mergeKey，避免把不同适用对象的规则并到一起。 */
    private static final Set<String> SCOPE_FIELDS = Set.of(
            "entity_type", "platform_type", "tenant_type", "contract_type",
            "property_type", "revenue_mode", "policy_program");

    private RuleMergeKey() {
    }

    public static String tier(String ownerCompanyKey) {
        return ownerCompanyKey == null || ownerCompanyKey.isBlank() ? PUBLIC : COMPANY;
    }

    /**
     * 义务键：只用于公共/公司分层叠加判定分组，不含层级/归属/处置（reviewRequired）。
     * 公式：scenario|leaseSegment|stage|scopeDiscriminator。
     */
    public static String obligationKey(String scenario, String leaseSegment, String stageText, String dsl) {
        return nz(scenario) + "|" + nz(leaseSegment) + "|" + stage(stageText) + "|" + scopeDiscriminator(dsl);
    }

    /** 公共与公司共用同一语义键，便于命中聚合；适用对象由 tier/ownerCompanyKey 区分。 */
    public static String familyKey(String scenario, String clauseTitle, String dsl) {
        return familyKey(scenario, clauseTitle, dsl, null);
    }

    /** 带命中后处置的语义键：确定违规与需人工复核不能并入同一家族（核查提示不可被确定违规吸收）。 */
    public static String familyKey(String scenario, String clauseTitle, String dsl, Boolean reviewRequired) {
        String base = nz(scenario) + "|" + stage(clauseTitle) + "|" + scopeDiscriminator(dsl);
        String tag = reviewDiscriminator(reviewRequired);
        return tag.isEmpty() ? base : base + "|" + tag;
    }

    /** 命中后处置判别：合并键/分支键的身份组成部分。null 不追加。 */
    public static String reviewDiscriminator(Boolean reviewRequired) {
        if (reviewRequired == null) return "";
        return reviewRequired ? "REVIEW=1" : "REVIEW=0";
    }

    /**
     * 义务阶段签名：用通用业务词区分“方案公示/公告/平台提交/合同/评估”等阶段。
     * 这是通用词表，不包含任何政策名、条款号或公司名。
     */
    public static String stage(String text) {
        String t = text == null ? "" : text.replaceAll("\\s+", "");
        if (t.contains("成交") && t.contains("公示")) return "AWARD_PUBLICITY";
        if (t.contains("招租方案") && (t.contains("公示") || t.contains("审议"))) return "SCHEME_PUBLICITY";
        if (t.contains("公告")) return "NOTICE";
        if (t.contains("提交") && (t.contains("平台") || t.contains("交易"))) return "PLATFORM_SUBMIT";
        if (t.contains("合同") && (t.contains("备案") || t.contains("报送") || t.contains("上传"))) return "CONTRACT_FILING";
        if (t.contains("合同")) return "CONTRACT";
        if (t.contains("评估")) return "APPRAISAL";
        if (t.contains("审批") || t.contains("批准")) return "APPROVAL";
        if (t.contains("备案")) return "FILING";
        if (t.contains("招租方案")) return "SCHEME";
        if (t.contains("招租") || t.contains("出租") || t.contains("租赁")) return "LEASING";
        return "GENERAL";
    }

    /** 主体/路径维度；同一义务下如果适用对象不同，不应合并为一个分支。 */
    public static String scopeDiscriminator(String dsl) {
        Set<String> out = new TreeSet<>();
        for (JsonNode c : conditions(dsl)) {
            String field = c.path("field").asText("");
            if (!SCOPE_FIELDS.contains(field)) continue;
            out.add(field + "=" + c.path("value").toString());
        }
        return String.join(",", out);
    }

    /**
     * 条件维度：同一维度内才比较严格度。
     * 材料只按材料名分维度，content 留在 conditionKey 里，避免把不同内容要求误合并。
     */
    public static String conditionDimension(String dsl) {
        return conditionDimension(dsl, null);
    }

    /** 带材料名规范化的条件维度：合并判定可传入等价类代表名，其余场景保持原文。 */
    public static String conditionDimension(String dsl, java.util.function.UnaryOperator<String> materialCanonical) {
        Set<String> out = new TreeSet<>();
        for (JsonNode c : conditions(dsl)) {
            String field = c.path("field").asText("");
            String op = c.path("op").asText("");
            if ("declaration_material".equals(field)) {
                String material = c.path("value").asText("");
                if (materialCanonical != null) material = materialCanonical.apply(material);
                out.add("material:" + material);
            } else {
                out.add(field + "|" + opClass(op));
            }
        }
        return String.join(",", out);
    }

    /** 完整条件键：包含 content 和值，用于识别同一分支的重复规则。 */
    public static String conditionKey(String dsl) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : conditions(dsl)) {
            out.add(c.path("field").asText("") + "|" + c.path("op").asText("")
                    + "|" + c.path("value").toString() + "|" + c.path("content").asText(""));
        }
        out.sort(Comparator.naturalOrder());
        return String.join(";", out);
    }

    public static List<JsonNode> conditions(String dsl) {
        List<JsonNode> out = new ArrayList<>();
        if (dsl == null || dsl.isBlank()) return out;
        try {
            JsonNode arr = JSON.readTree(dsl);
            if (arr != null && arr.isArray()) {
                arr.forEach(out::add);
            }
        } catch (Exception ignore) {
            // 无法解析的 DSL 不参与自动归族；调用方会把它留在人工审核。
        }
        return out;
    }

    private static String opClass(String op) {
        return switch (op) {
            case "gt", "gte", "lt", "lte" -> "RANGE";
            case "in", "not_in" -> "SET";
            case "lt_field" -> "FIELD";
            case "submitted", "stated" -> "MATERIAL";
            default -> "EQ";
        };
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    /** 供预览去重使用：同一组条件与内容视为同一分支。 */
    public static String branchKey(String mergeKey, String dsl) {
        return branchKey(mergeKey, dsl, null);
    }

    /** 带命中后处置的分支键：同条件不同处置是不同分支，确定违规不得吸收需人工复核的提示。 */
    public static String branchKey(String mergeKey, String dsl, Boolean reviewRequired) {
        String base = nz(mergeKey) + "#" + conditionKey(dsl);
        String tag = reviewDiscriminator(reviewRequired);
        return tag.isEmpty() ? base : base + "#" + tag;
    }

    /** 去重后保留顺序，便于稳定输出。 */
    public static List<String> distinct(List<String> in) {
        return new ArrayList<>(new LinkedHashSet<>(in));
    }
}
