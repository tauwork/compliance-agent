package com.pcmvp.policy.ingest.ocr;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * OCR 配置。全部可用环境变量覆盖（APP_INGEST_OCR_*），镜像不用改。
 * <p>默认 enabled=false：没配置就明确说"未配置"，不要静默降级成"解析成功但少了几页"。
 */
@Component
@ConfigurationProperties(prefix = "app.ingest.ocr")
public class OcrProperties {

    /** 总开关。开启且 endpoint 非空才认为可用 */
    private boolean enabled = false;

    /** OCR 服务地址，POST multipart/form-data，字段名见 fileField */
    private String endpoint;

    /** 可选鉴权头：Authorization: Bearer {apiKey} */
    private String apiKey;

    /** multipart 文件字段名 */
    private String fileField = "file";

    /** 返回 JSON 中文本字段路径，支持 a.b.c；留空则按常见字段自动探测 */
    private String textField = "text";

    /** 引擎标识，仅用于记录与排障 */
    private String engine = "http-ocr";

    /** OCR 渲染分辨率：低于 150 中文小字会糊，高于 300 收益递减且慢 */
    private int dpi = 200;

    /** 单页识别超时 */
    private int timeoutSeconds = 60;

    /** 单份文件最多 OCR 页数：分钟级操作必须有上限 */
    private int maxPages = 200;

    /** 平均置信度低于该值转人工校对 */
    private double minConfidence = 0.75;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getFileField() {
        return fileField;
    }

    public void setFileField(String fileField) {
        this.fileField = fileField;
    }

    public String getTextField() {
        return textField;
    }

    public void setTextField(String textField) {
        this.textField = textField;
    }

    public String getEngine() {
        return engine;
    }

    public void setEngine(String engine) {
        this.engine = engine;
    }

    public int getDpi() {
        return dpi;
    }

    public void setDpi(int dpi) {
        this.dpi = dpi;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public int getMaxPages() {
        return maxPages;
    }

    public void setMaxPages(int maxPages) {
        this.maxPages = maxPages;
    }

    public double getMinConfidence() {
        return minConfidence;
    }

    public void setMinConfidence(double minConfidence) {
        this.minConfidence = minConfidence;
    }

    public boolean usable() {
        return enabled && endpoint != null && !endpoint.isBlank();
    }
}
