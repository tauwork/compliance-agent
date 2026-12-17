package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * semantic-roles.yml 里的一条规则名护栏。
 *
 * <p>护栏按「字段语义」触发，不绑定政策或条款号：规则名/DSL/条款文本满足触发条件、
 * 且要求字段缺失时拦截。新增或调整判定形状只改配置，不改 Java。
 *
 * <p>触发逻辑（全部可省略）：
 * <ol>
 *   <li>namePhrases：规则名包含任一词才检查；空 = 对所有规则生效；excludeNamePhrases 反向排除。</li>
 *   <li>clausePhrases：所引条款原文包含任一词才检查。</li>
 *   <li>field：DSL 用到该字段才检查。</li>
 *   <li>forbidValues / arrayContainsValues：field 的取值命中其一才检查（数组值用后者）。</li>
 *   <li>forbidOps / arrayContainsValues 组合：限定上述取值命中的操作符（如只拦 eq=... 与 not_in 包含 ...）。</li>
 *   <li>requireField / requireAnyFields：DSL 缺少要求的字段时拦截。</li>
 * </ol>
 * 没有 requireField/requireAnyFields 时，触发即拦截（用于“该字段不能表达该判定”类护栏）。
 */
public class DslNameRule {

    /** 规则名触发词（去空白匹配）；空 = 对所有规则生效。 */
    private List<String> namePhrases = new ArrayList<>();
    /** 规则名排除词：命中任一则跳过本条护栏。 */
    private List<String> excludeNamePhrases = new ArrayList<>();
    /** 条款原文（去空白）须包含任一词才检查。 */
    private List<String> clausePhrases = new ArrayList<>();
    /** 触发字段：DSL 用到该字段才检查；空 = 不看 DSL 字段。 */
    private String field;
    /** 触发字段后缀（按字段名通用匹配，如 _lawfulness）；空 = 不用后缀。 */
    private String fieldSuffix;
    /** field 的标量取值命中其一才检查。 */
    private List<String> forbidValues = new ArrayList<>();
    /** field 的数组取值包含其一才检查。 */
    private List<String> arrayContainsValues = new ArrayList<>();
    /** forbidValues/arrayContainsValues 只在这些操作符上生效；空 = 全部操作符。 */
    private List<String> forbidOps = new ArrayList<>();
    /** DSL 必须包含该字段，缺失即拦截。 */
    private String requireField;
    /** DSL 必须包含其中任一字段，全缺即拦截。 */
    private List<String> requireAnyFields = new ArrayList<>();
    /** 拦截文案，通用描述，不带具体条号。 */
    private String reason;

    public List<String> getNamePhrases() {
        return namePhrases;
    }

    public void setNamePhrases(List<String> namePhrases) {
        this.namePhrases = namePhrases == null ? new ArrayList<>() : namePhrases;
    }

    public List<String> getExcludeNamePhrases() {
        return excludeNamePhrases;
    }

    public void setExcludeNamePhrases(List<String> excludeNamePhrases) {
        this.excludeNamePhrases = excludeNamePhrases == null ? new ArrayList<>() : excludeNamePhrases;
    }

    public List<String> getClausePhrases() {
        return clausePhrases;
    }

    public void setClausePhrases(List<String> clausePhrases) {
        this.clausePhrases = clausePhrases == null ? new ArrayList<>() : clausePhrases;
    }

    public String getField() {
        return field;
    }

    public void setField(String field) {
        this.field = field;
    }

    public String getFieldSuffix() {
        return fieldSuffix;
    }

    public void setFieldSuffix(String fieldSuffix) {
        this.fieldSuffix = fieldSuffix;
    }

    public List<String> getForbidValues() {
        return forbidValues;
    }

    public void setForbidValues(List<String> forbidValues) {
        this.forbidValues = forbidValues == null ? new ArrayList<>() : forbidValues;
    }

    public List<String> getArrayContainsValues() {
        return arrayContainsValues;
    }

    public void setArrayContainsValues(List<String> arrayContainsValues) {
        this.arrayContainsValues = arrayContainsValues == null ? new ArrayList<>() : arrayContainsValues;
    }

    public List<String> getForbidOps() {
        return forbidOps;
    }

    public void setForbidOps(List<String> forbidOps) {
        this.forbidOps = forbidOps == null ? new ArrayList<>() : forbidOps;
    }

    public String getRequireField() {
        return requireField;
    }

    public void setRequireField(String requireField) {
        this.requireField = requireField;
    }

    public List<String> getRequireAnyFields() {
        return requireAnyFields;
    }

    public void setRequireAnyFields(List<String> requireAnyFields) {
        this.requireAnyFields = requireAnyFields == null ? new ArrayList<>() : requireAnyFields;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
