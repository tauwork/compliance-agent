package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.List;

/** 一条确定性规则模式。字段必须落在 allowedFields 里才产出 FACT。 */
public class RulePattern {

    private String code;
    private String modality;
    private String textContains;
    private String textRegex;
    private String field;
    private String op;
    private String value;
    private Integer valueGroup;
    private Integer valueScale;
    private String kind = "FACT";
    private String name;
    private String severity;
    private List<RuleCondition> conditions = new ArrayList<>();

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getModality() {
        return modality;
    }

    public void setModality(String modality) {
        this.modality = modality;
    }

    public String getTextContains() {
        return textContains;
    }

    public void setTextContains(String textContains) {
        this.textContains = textContains;
    }

    public String getTextRegex() {
        return textRegex;
    }

    public void setTextRegex(String textRegex) {
        this.textRegex = textRegex;
    }

    public String getField() {
        return field;
    }

    public void setField(String field) {
        this.field = field;
    }

    public String getOp() {
        return op;
    }

    public void setOp(String op) {
        this.op = op;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public Integer getValueGroup() {
        return valueGroup;
    }

    public void setValueGroup(Integer valueGroup) {
        this.valueGroup = valueGroup;
    }

    public Integer getValueScale() {
        return valueScale;
    }

    public void setValueScale(Integer valueScale) {
        this.valueScale = valueScale;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getSeverity() {
        return severity;
    }

    public void setSeverity(String severity) {
        if (severity == null || severity.isBlank()) {
            this.severity = severity;
            return;
        }
        String normalized = com.pcmvp.rule.service.RuleSeverity.normalize(severity);
        if (normalized == null) {
            throw new IllegalArgumentException("规则模式级别只能是红/黄：" + severity);
        }
        this.severity = normalized;
    }

    public List<RuleCondition> getConditions() {
        return conditions;
    }

    public void setConditions(List<RuleCondition> conditions) {
        this.conditions = conditions;
    }
}
