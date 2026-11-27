package com.pcmvp.agent.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 问答召回配置（P0-1 ~ P0-3）。
 * <p>环境变量：CHAT_RETRIEVAL / CHAT_MAX_SOURCES / CHAT_MIN_SCORE / CHAT_MAX_CONTEXT_CHARS。
 */
@Component
@ConfigurationProperties(prefix = "app.chat")
public class ChatProperties {

    /** auto：有可用分片走 chunk，否则回退 clause；chunk/clause 可强制。 */
    private String retrieval = "auto";

    /** 最多引用条数。 */
    private int maxSources = 5;

    /** 拒答阈值：topScore 低于该值不调用 LLM。 */
    private double minScore = 2.0;

    /** 拼给模型的依据正文预算（字符）。 */
    private int maxContextChars = 12000;

    public String getRetrieval() {
        return retrieval;
    }

    public void setRetrieval(String retrieval) {
        this.retrieval = retrieval;
    }

    public int getMaxSources() {
        return maxSources;
    }

    public void setMaxSources(int maxSources) {
        this.maxSources = maxSources;
    }

    public double getMinScore() {
        return minScore;
    }

    public void setMinScore(double minScore) {
        this.minScore = minScore;
    }

    public int getMaxContextChars() {
        return maxContextChars;
    }

    public void setMaxContextChars(int maxContextChars) {
        this.maxContextChars = maxContextChars;
    }
}
