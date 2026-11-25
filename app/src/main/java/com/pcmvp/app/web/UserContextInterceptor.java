package com.pcmvp.app.web;

import com.pcmvp.llm.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 用户身份透传：从请求头 X-User-Id 写入 ThreadLocal，供 LLM 留痕读取。
 * 无请求头 → null，不报错；请求结束必须清理，避免容器线程复用串号。
 */
@Component
public class UserContextInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Long userId = parse(request.getHeader("X-User-Id"));
        UserContext.set(userId);
        if (userId != null) {
            MDC.put("userId", String.valueOf(userId));
        }
        return true;
    }

    /**
     * 只清理 ThreadLocal。MDC 由 RequestLogFilter 在请求结束时统一清理，
     * 保证访问日志仍能带上 userId。
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
    }

    private Long parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null; // 非法请求头按未提供处理，不阻断请求
        }
    }
}
