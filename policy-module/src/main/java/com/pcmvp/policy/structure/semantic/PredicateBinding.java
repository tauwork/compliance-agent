package com.pcmvp.policy.structure.semantic;

/** 许可项绑定到谓词代号，不直接生成命中规则。 */
public class PredicateBinding {

    private String textContains;
    private String code;
    private String name;
    private String articleNo;
    private String valueType;
    private String branches;

    /** 例外集合对应的派生判定字段（如 nonpublic_lawfulness），规则 DSL 引用该字段即视为引用该例外。 */
    private String derivedField;

    public String getTextContains() {
        return textContains;
    }

    public void setTextContains(String textContains) {
        this.textContains = textContains;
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
