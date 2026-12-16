package com.pcmvp.rule.model;

import org.springframework.http.HttpStatus;

/**
 * 条线隔离的业务异常：响应体固定带 code 与 message，由 app 模块的全局处理器转成 HTTP 状态。
 * <p>为什么不用 ResponseStatusException：它带不出错误码，前端无法区分"缺条线"和"条线不一致"。
 */
public class SegmentException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    private SegmentException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    /** 租赁子库 / 申报单 / 规则缺少条线。 */
    public static SegmentException required(String message) {
        return new SegmentException(HttpStatus.BAD_REQUEST, "LEASE_SEGMENT_REQUIRED", message);
    }

    /** 政策内容与所选条线强冲突。 */
    public static SegmentException conflict(String message) {
        return new SegmentException(HttpStatus.CONFLICT, "LEASE_SEGMENT_CONFLICT", message);
    }

    /** 规则与规则集条线不一致。 */
    public static SegmentException ruleMismatch(String message) {
        return new SegmentException(HttpStatus.BAD_REQUEST, "RULE_SEGMENT_MISMATCH", message);
    }

    /** 审核场景跨条线勾选知识库 / 规则集。 */
    public static SegmentException linkMismatch(String message) {
        return new SegmentException(HttpStatus.BAD_REQUEST, "SEGMENT_LINK_MISMATCH", message);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
