package com.pcmvp.policy.ingest.ocr;

/**
 * OCR 引擎抽象。摄取层只依赖这一层，换服务商不改业务代码。
 * <p>刻意同步（一页一次调用）：OCR 是分钟级的，异步由 worker 负责，
 * 引擎内部再开线程池只会让"进度"和"限流"都失控。
 */
public interface OcrEngine {

    /** 是否已配置可用。false 时摄取层必须明确拒绝需要 OCR 的文件，而不是假装成功 */
    boolean available();

    /** 不可用原因，直接展示给用户 */
    String unavailableReason();

    /** 引擎标识，落到 ocr_engine */
    String name();

    /**
     * 识别一页图片。
     *
     * @param imageBytes PNG/JPG 原始字节
     * @param filename   仅用于生成 multipart 文件名，如 page-3.png
     */
    OcrResult recognize(byte[] imageBytes, String filename);
}
