package com.pcmvp.agent.service;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * field-guide.yml 的绑定模型。字段字典唯一数据源，加载与校验见 {@link FieldGuideRegistry}。
 * 禁止在 Java 里另建字段/取值副本（漂移历史见 FieldGuideRegistry 注释）。
 */
public class FieldGuide {

    /** 三域共享段：declaration_material 原语行。 */
    private Common common;
    private Map<String, Domain> domains = new LinkedHashMap<>();

    public static class Common {
        private String materialField;
        private String materialPrimitive;
        private String materialSuffix;

        public String getMaterialField() { return materialField; }
        public void setMaterialField(String materialField) { this.materialField = materialField; }
        public String getMaterialPrimitive() { return materialPrimitive; }
        public void setMaterialPrimitive(String materialPrimitive) { this.materialPrimitive = materialPrimitive; }
        public String getMaterialSuffix() { return materialSuffix; }
        public void setMaterialSuffix(String materialSuffix) { this.materialSuffix = materialSuffix; }
    }

    public static class Domain {
        private List<FieldEntry> fields = new ArrayList<>();
        /** 可选；guarantee 域无示例（渲染为末尾空行，与旧文本一致）。 */
        private ExampleRule exampleRule;

        public List<FieldEntry> getFields() { return fields; }
        public void setFields(List<FieldEntry> fields) { this.fields = fields; }
        public ExampleRule getExampleRule() { return exampleRule; }
        public void setExampleRule(ExampleRule exampleRule) { this.exampleRule = exampleRule; }
    }

    /** 一条指南行。name 为单字段简写；names 非单元素时表示多字段合一行（如 asset 的四个金额字段）。 */
    public static class FieldEntry {
        private String name;
        private List<String> names;
        private String guide;
        /** 声明即校验：eq/neq 取值必须在列表内（仅用于校验本就要拦的封闭枚举）。 */
        private List<String> values = new ArrayList<>();
        private String rejectLabel;
        /** 参与恒真阈值护栏（旧 isNumericField 集合）。 */
        private boolean thresholdGuard;
        /** 字段类型：number | bool | enum | string；旧字段可省略，按 values/指南前缀推断。 */
        private String type;
        /** 仅枚举字段可选：无法判断时的兜底取值（必须属于 values）。 */
        private String unknownValue;

        public boolean hasValues() { return values != null && !values.isEmpty(); }

        /** 字段类型的生效值：显式声明优先，否则由 values / 指南前缀推断（兼容旧字段）。 */
        public String resolvedType() {
            if (type != null && !type.isBlank()) return type.trim().toLowerCase();
            if (hasValues()) return "enum";
            if (guide != null) {
                if (guide.startsWith("数值")) return "number";
                if (guide.startsWith("布尔")) return "bool";
            }
            return "string";
        }

        /** name 与 names 二选一；统一归一化为 names。 */
        public List<String> getNames() {
            if (names != null && !names.isEmpty()) return names;
            return name != null ? List.of(name) : null;
        }

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public List<String> getNamesRaw() { return names; }
        public void setNames(List<String> names) { this.names = names; }
        public String getGuide() { return guide; }
        public void setGuide(String guide) { this.guide = guide; }
        public List<String> getValues() { return values; }
        public void setValues(List<String> values) { this.values = values; }
        public String getRejectLabel() { return rejectLabel; }
        public void setRejectLabel(String rejectLabel) { this.rejectLabel = rejectLabel; }
        public boolean isThresholdGuard() { return thresholdGuard; }
        public void setThresholdGuard(boolean thresholdGuard) { this.thresholdGuard = thresholdGuard; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getUnknownValue() { return unknownValue; }
        public void setUnknownValue(String unknownValue) { this.unknownValue = unknownValue; }
    }

    /** 渲染为 prompt 里的「示例：{...}」行；字段声明顺序即 JSON 键序。 */
    @JsonPropertyOrder({"itemRef", "name", "reviewRequired", "evidenceQuote", "dsl"})
    public static class ExampleRule {
        private String itemRef;
        private String name;
        private Boolean reviewRequired;
        private String evidenceQuote;
        private List<Map<String, Object>> dsl = new ArrayList<>();

        public String getItemRef() { return itemRef; }
        public void setItemRef(String itemRef) { this.itemRef = itemRef; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Boolean getReviewRequired() { return reviewRequired; }
        public void setReviewRequired(Boolean reviewRequired) { this.reviewRequired = reviewRequired; }
        public String getEvidenceQuote() { return evidenceQuote; }
        public void setEvidenceQuote(String evidenceQuote) { this.evidenceQuote = evidenceQuote; }
        public List<Map<String, Object>> getDsl() { return dsl; }
        public void setDsl(List<Map<String, Object>> dsl) { this.dsl = dsl; }
    }

    public Common getCommon() { return common; }
    public void setCommon(Common common) { this.common = common; }
    public Map<String, Domain> getDomains() { return domains; }
    public void setDomains(Map<String, Domain> domains) { this.domains = domains; }
}
