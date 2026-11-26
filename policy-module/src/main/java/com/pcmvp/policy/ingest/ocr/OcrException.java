package com.pcmvp.policy.ingest.ocr;

/** OCR 调用失败。消息面向使用者，不暴露堆栈与内部地址。 */
public class OcrException extends RuntimeException {

    public OcrException(String message) {
        super(message);
    }

    public OcrException(String message, Throwable cause) {
        super(message, cause);
    }
}
