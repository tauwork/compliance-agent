package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * semantic-roles.yml 里的一条 DSL 伴随要求护栏。
 *
 * <p>护栏是通用的，不绑定政策或条款号：只有当所引条款原文（groundPhrases 接地词）
 * 确实声明了这项伴随要求时，规则里缺了它才拦截；条款没声明就放行，
 * 避免一个政策的判定形状跨政策误杀其它政策的规则。
 */
public class DslCompanionRule {

    /** 规则名触发词：规则名（去空白）包含任一词才检查。 */
    private List<String> namePhrases = new ArrayList<>();
    /** 触发字段：规则 DSL 用到该字段才检查。 */
    private String field;
    /** 要求 DSL 必须包含的字段（与 requireConditions 二选一）。 */
    private String requireField;
    /** 前置条件：DSL 已包含这些条件才检查（如先命中下限阈值）。 */
    private List<Condition> whenConditions = new ArrayList<>();
    /** 要求 DSL 必须包含的具体条件。 */
    private List<Condition> requireConditions = new ArrayList<>();
    /** 接地词：接地文本（去空白）包含任一词才拦截。 */
    private List<String> groundPhrases = new ArrayList<>();
    /**
     * 接地范围。{@code item} = 该项原文加上它前面最近的列举引导句；
     * 空或其他值 = 整段条款。没有单独条款项时退回整段条款。
     */
    private String groundScope;
    /** 拦截文案，通用描述，不带具体条号。 */
    private String reason;

    public List<String> getNamePhrases() {
        return namePhrases;
    }

    public void setNamePhrases(List<String> namePhrases) {
        this.namePhrases = namePhrases == null ? new ArrayList<>() : namePhrases;
    }

    public String getField() {
        return field;
    }

    public void setField(String field) {
        this.field = field;
    }

    public String getRequireField() {
        return requireField;
    }

    public void setRequireField(String requireField) {
        this.requireField = requireField;
    }

    public List<Condition> getWhenConditions() {
        return whenConditions;
    }

    public void setWhenConditions(List<Condition> whenConditions) {
        this.whenConditions = whenConditions == null ? new ArrayList<>() : whenConditions;
    }

    public List<Condition> getRequireConditions() {
        return requireConditions;
    }

    public void setRequireConditions(List<Condition> requireConditions) {
        this.requireConditions = requireConditions == null ? new ArrayList<>() : requireConditions;
    }

    public List<String> getGroundPhrases() {
        return groundPhrases;
    }

    public void setGroundPhrases(List<String> groundPhrases) {
        this.groundPhrases = groundPhrases == null ? new ArrayList<>() : groundPhrases;
    }

    public String getGroundScope() {
        return groundScope;
    }

    public void setGroundScope(String groundScope) {
        this.groundScope = groundScope;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    /** 一条具体条件：字段、操作符、数值。 */
    public static class Condition {

        private String field;
        private String op;
        private double value;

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

        public double getValue() {
            return value;
        }

        public void setValue(double value) {
            this.value = value;
        }
    }
}
