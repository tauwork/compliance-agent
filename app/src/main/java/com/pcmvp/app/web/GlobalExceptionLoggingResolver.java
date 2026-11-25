package com.pcmvp.app.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 统一异常日志出口：只负责记录，不改变原有响应。
 * 返回 null 表示继续交给 Spring MVC 默认异常解析链，避免改变现有接口错误响应结构。
 * 由 {@link WebConfig#extendHandlerExceptionResolvers} 显式注册到解析链首位，
 * 不做成 Bean，避免 DispatcherServlet 的 Bean 扫描与 MVC 解析链重复注册导致一条异常记两遍。
 */
public class GlobalExceptionLoggingResolver implements HandlerExceptionResolver {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionLoggingResolver.class);

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response,
                                         Object handler, Exception ex) {
        String method = request.getMethod();
        String uri = request.getRequestURI();

        if (ex instanceof ResponseStatusException rse) {
            int status = rse.getStatusCode().value();
            if (rse.getStatusCode().is4xxClientError()) {
                log.warn("api {} {} status={} reason={}", method, uri, status, rse.getReason());
            } else {
                log.error("api {} {} status={} reason={}", method, uri, status, rse.getReason(), ex);
            }
        } else if (ex instanceof NoResourceFoundException) {
            // 扫描器/写错路径的 404：不是服务端故障，不记堆栈、不占 ERROR
            log.warn("api {} {} status=404 no handler", method, uri);
        } else {
            log.error("api {} {} unhandled exception", method, uri, ex);
        }
        return null;
    }
}
