package com.pcmvp.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * LLM 的非连接配置（OpenAI兼容接口）。
 *
 * <p>连接参数（baseUrl / apiKey / model / reasonerModel / timeoutSeconds）已全部移到
 * {@code sys_model_provider} 由界面维护；这里只保留演示降级开关与成本单价。
 * 不允许再从环境变量注入连接参数，否则"界面关闭 LLM"会被环境里的密钥悄悄复活。
 */
@ConfigurationProperties(prefix = "app.llm")
public class LlmProperties {

    /** 演示降级模式：API不可用时回放缓存结果（现场演示保障，核心判定链路不依赖LLM） */
    private boolean demoFallback = true;

    /**
     * 结构化抽取类用途（拆解/域分类/附件抽取/内容核查）的采样温度。
     * 低温能收敛每次产出条数的抖动；对话/归因不传温度，保持模型默认。负数 = 不传。
     */
    private double structuredTemperature = 0.2;

    /** 输入 token 单价（CNY / 百万 token）。未配置 = null，看板成本显示 —，禁止硬编码具体价格。 */
    private java.math.BigDecimal promptPricePerMillion;

    /** 输出 token 单价（CNY / 百万 token）。未配置 = null，看板成本显示 —，禁止硬编码具体价格。 */
    private java.math.BigDecimal completionPricePerMillion;

    public boolean isDemoFallback() { return demoFallback; }
    public void setDemoFallback(boolean v) { this.demoFallback = v; }
    public double getStructuredTemperature() { return structuredTemperature; }
    public void setStructuredTemperature(double v) { this.structuredTemperature = v; }
    public java.math.BigDecimal getPromptPricePerMillion() { return promptPricePerMillion; }
    public void setPromptPricePerMillion(java.math.BigDecimal v) { this.promptPricePerMillion = v; }
    public java.math.BigDecimal getCompletionPricePerMillion() { return completionPricePerMillion; }
    public void setCompletionPricePerMillion(java.math.BigDecimal v) { this.completionPricePerMillion = v; }
}
