package com.pcmvp.app.web;

import com.pcmvp.rule.model.SegmentException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 条线隔离业务异常统一出口：响应体固定带 code 与 message，前端据此区分缺条线 / 条线冲突 / 条线不一致。
 * <p>只处理 {@link SegmentException}，不改变其他异常的既有响应结构。
 */
@RestControllerAdvice
public class SegmentExceptionHandler {

    @ExceptionHandler(SegmentException.class)
    public ResponseEntity<Map<String, Object>> onSegment(SegmentException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", e.code());
        body.put("message", e.getMessage());
        return ResponseEntity.status(e.status()).body(body);
    }
}
