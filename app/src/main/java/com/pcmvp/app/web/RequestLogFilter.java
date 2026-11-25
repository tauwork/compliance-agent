package com.pcmvp.app.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 接入层统一日志：为每个 /api/** 请求注入 traceId / userId，记录方法、路径、状态码和耗时。
 * traceId 优先沿用调用方 X-Request-Id，否则生成；响应头回写，便于前端与日志对账。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLogFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);
    private static final Pattern TRACE_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Pattern USER_ID_PATTERN = Pattern.compile("\\d{1,19}");
    private static final String TRACE_ID = "traceId";
    private static final String USER_ID = "userId";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId = resolveTraceId(request.getHeader("X-Request-Id"));
        String userId = resolveUserId(request.getHeader("X-User-Id"));
        MDC.put(TRACE_ID, traceId);
        if (userId != null) {
            MDC.put(USER_ID, userId);
        }

        response.setHeader("X-Request-Id", traceId);
        long start = System.currentTimeMillis();
        String method = request.getMethod();
        String uri = request.getRequestURI();
        Throwable error = null;
        try {
            filterChain.doFilter(request, response);
        } catch (Exception e) {
            error = e;
            throw e;
        } finally {
            int status = error == null ? response.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            long cost = System.currentTimeMillis() - start;
            if (error == null) {
                log.info("api {} {} status={} cost={}ms", method, uri, status, cost);
            } else {
                log.info("api {} {} status={} cost={}ms error={}", method, uri, status, cost,
                        error.getClass().getSimpleName());
            }
            MDC.remove(TRACE_ID);
            MDC.remove(USER_ID);
        }
    }

    private String resolveTraceId(String raw) {
        if (raw != null && TRACE_ID_PATTERN.matcher(raw.trim()).matches()) {
            return raw.trim();
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    private String resolveUserId(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return USER_ID_PATTERN.matcher(value).matches() ? value : null;
    }
}
