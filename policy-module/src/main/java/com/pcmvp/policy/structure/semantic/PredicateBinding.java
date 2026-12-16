package com.pcmvp.policy.structure.semantic;

/** 许可项绑定到谓词代号，不直接生成命中规则。 */
public class PredicateBinding {

    private String textContains;
    private java.util.List<String> textContainsAny;
    private String code;
    private String name;
    private String articleNo;
    private String valueType;
    private String branches;

    /** 例外集合对应的派生判定字段（如 nonpublic_lawfulness），规则 DSL 引用该字段即视为引用该例外。 */
    private String derivedField;

    /** 该谓词只在 appliesField 的事实取值等于 appliesValue 时才派生。 */
    private String appliesField;
    private String appliesValue;

    public String getTextContains() {
        return textContains;
    }

    public void setTextContains(String textContains) {
        this.textContains = textContains;
    }

    public java.util.List<String> getTextContainsAny() {
        return textContainsAny;
    }

    public void setTextContainsAny(java.util.List<String> textContainsAny) {
        this.textContainsAny = textContainsAny;
    }

    public String getAppliesField() {
        return appliesField;
    }

    public void setAppliesField(String appliesField) {
        this.appliesField = appliesField;
    }

    public String getAppliesValue() {
        return appliesValue;
    }

    public void setAppliesValue(String appliesValue) {
        this.appliesValue = appliesValue;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getArticleNo() {
        return articleNo;
    }

    public void setArticleNo(String articleNo) {
        this.articleNo = articleNo;
    }

    public String getValueType() {
        return valueType;
    }

    public void setValueType(String valueType) {
        this.valueType = valueType;
    }

    public String getBranches() {
        return branches;
    }

    public void setBranches(String branches) {
        this.branches = branches;
    }

    public String getDerivedField() {
        return derivedField;
    }

    public void setDerivedField(String derivedField) {
        this.derivedField = derivedField;
    }
}
