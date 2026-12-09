package com.pcmvp.policy.structure.semantic;

/** ruleTemplates 里的单个 DSL 条件。value 可以是字符串、布尔、数字或列表。 */
public class TemplateCondition {

    private String field;
    private String op;
    private Object value;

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

    public Object getValue() {
        return value;
    }

    public void setValue(Object value) {
        this.value = value;
    }
}
