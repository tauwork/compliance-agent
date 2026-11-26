package com.pcmvp.policy.ingest;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 摄取相关配置，均可用环境变量覆盖（APP_INGEST_*），不改 application.yml 也能上生产。 */
@Component
@ConfigurationProperties(prefix = "app.ingest")
public class IngestProperties {

    /** 原文件存放根目录（相对进程工作目录或绝对路径） */
    private String storagePath = "policy-files";

    /** 单文件上限，默认 50MB */
    private long maxFileSizeBytes = 50L * 1024 * 1024;

    /** PDF 页数上限，防大文件把堆打满 */
    private int pdfMaxPages = 500;

    /** 原页预览渲染 DPI */
    private int pdfRenderDpi = 120;

    /** 单页渲染像素上限，超过则拒绝渲染 */
    private long maxRenderPixels = 40_000_000L;

    /** 全文长度上限 */
    private int maxChars = 2_000_000;

    /** 单分片字符数上限，超过则二次切分（policy_chunk.content 是 TEXT，64KB） */
    private int maxChunkChars = 6000;

    /** 单页判定为扫描页的字符数阈值 */
    private int scannedPageChars = 20;

    /** 条款号命中率低于该值即要求人工校对 */
    private double clauseHintThreshold = 0.8;

    public String getStoragePath() {
        return storagePath;
    }

    public void setStoragePath(String storagePath) {
        this.storagePath = storagePath;
    }

    public long getMaxFileSizeBytes() {
        return maxFileSizeBytes;
    }

    public void setMaxFileSizeBytes(long maxFileSizeBytes) {
        this.maxFileSizeBytes = maxFileSizeBytes;
    }

    public int getPdfMaxPages() {
        return pdfMaxPages;
    }

    public void setPdfMaxPages(int pdfMaxPages) {
        this.pdfMaxPages = pdfMaxPages;
    }

    public int getPdfRenderDpi() {
        return pdfRenderDpi;
    }

    public void setPdfRenderDpi(int pdfRenderDpi) {
        this.pdfRenderDpi = pdfRenderDpi;
    }

    public long getMaxRenderPixels() {
        return maxRenderPixels;
    }

    public void setMaxRenderPixels(long maxRenderPixels) {
        this.maxRenderPixels = maxRenderPixels;
    }

    public int getMaxChars() {
        return maxChars;
    }

    public void setMaxChars(int maxChars) {
        this.maxChars = maxChars;
    }

    public int getMaxChunkChars() {
        return maxChunkChars;
    }

    public void setMaxChunkChars(int maxChunkChars) {
        this.maxChunkChars = maxChunkChars;
    }

    public int getScannedPageChars() {
        return scannedPageChars;
    }

    public void setScannedPageChars(int scannedPageChars) {
        this.scannedPageChars = scannedPageChars;
    }

    public double getClauseHintThreshold() {
        return clauseHintThreshold;
    }

    public void setClauseHintThreshold(double clauseHintThreshold) {
        this.clauseHintThreshold = clauseHintThreshold;
    }
}
