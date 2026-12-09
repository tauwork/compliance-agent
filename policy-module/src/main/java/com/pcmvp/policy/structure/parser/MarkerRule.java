package com.pcmvp.policy.structure.parser;

/**
 * 一种条内编号体例。
 *
 * <p>{@code regex} 必须整行匹配行首编号：group 1 = 原文编号文本（如 {@code （一）}、{@code 1.}），
 * group {@code numGroup} = 编号数字（如 {@code 一}、{@code 1}、{@code ①}）。
 *
 * <p>本类可由 YAML 反序列化；解析器启动时编译成 {@link CompiledMarkerRule}。
 */
public class MarkerRule {

    /** ITEM / SUBITEM */
    private String type = DocumentNode.ITEM;

    private String regex;

    private String numGroup = "num";

    /** literal：编号按原文保留；arabic：编号统一成 {@code 1.}。 */
    private String markerStyle = "literal";

    public MarkerRule() {
    }

    public MarkerRule(String type, String regex, String numGroup, String markerStyle) {
        this.type = type;
        this.regex = regex;
        this.numGroup = numGroup;
        this.markerStyle = markerStyle;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getRegex() {
        return regex;
    }

    public void setRegex(String regex) {
        this.regex = regex;
    }

    public String getNumGroup() {
        return numGroup;
    }

    public void setNumGroup(String numGroup) {
        this.numGroup = numGroup;
    }

    public String getMarkerStyle() {
        return markerStyle;
    }

    public void setMarkerStyle(String markerStyle) {
        this.markerStyle = markerStyle;
    }
}
