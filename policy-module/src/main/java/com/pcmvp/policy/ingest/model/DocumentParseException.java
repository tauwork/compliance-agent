package com.pcmvp.policy.ingest.model;

/**
 * 解析期异常。携带的是给用户看的话术，不包堆栈细节：
 * 摄取失败的原因要能直接显示在预览页上，让用户决定重传还是改走粘贴。
 */
public class DocumentParseException extends RuntimeException {

    public DocumentParseException(String message) {
        super(message);
    }

    public DocumentParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
