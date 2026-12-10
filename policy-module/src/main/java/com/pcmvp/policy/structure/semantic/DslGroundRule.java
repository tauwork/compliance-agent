package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * semantic-roles.yml 里的一条字段接地护栏。
 *
 * <p>护栏是通用的，不绑定政策或条款号：规则 DSL 使用 {@link #field} 时，
 * 所引条款原文必须同时声明 {@link #topicPhrases}（字段对应的主题）与
 * {@link #groundPhrases}（字段语义在条款中的出处用语），否则按
 * {@link #reason} 的通用规则形状描述拦截；条款换一种说法声明了同一要求
 * （命中主题词与约定动词）即放行，避免按某个政策的措辞写死。
 */
public class DslGroundRule {

    /** 触发字段：规则 DSL 用到该字段才检查。 */
    private String field;
    /** 主题词：条款原文（去空白）必须包含其中之一，说明条款在讲该字段对应的事项。 */
    private List<String> topicPhrases = new ArrayList<>();
    /** 接地词：条款原文（去空白）必须包含其中之一，说明条款声明了"约定/明确"类合同要求。 */
    private List<String> groundPhrases = new ArrayList<>();
    /** 拦截文案，通用规则形状描述，不带具体条号。 */
    private String reason;

    public String getField() {
        return field;
    }

    public void setField(String field) {
        this.field = field;
    }

    public List<String> getTopicPhrases() {
        return topicPhrases;
    }

    public void setTopicPhrases(List<String> topicPhrases) {
        this.topicPhrases = topicPhrases == null ? new ArrayList<>() : topicPhrases;
    }

    public List<String> getGroundPhrases() {
        return groundPhrases;
    }

    public void setGroundPhrases(List<String> groundPhrases) {
        this.groundPhrases = groundPhrases == null ? new ArrayList<>() : groundPhrases;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
