package com.pcmvp.policy.structure.semantic;

/** 模式里的一个 AND 条件。值保持字符串，写出 DSL 时再转成数字或布尔。 */
public class RuleCondition {

    private String field;
    private String op;
    private String value;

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
}
