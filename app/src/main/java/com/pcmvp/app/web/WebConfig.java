package com.pcmvp.app.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/** Web 层横切配置：仅对 /api/** 注入用户上下文；异常日志解析器插到解析链首位。 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final UserContextInterceptor userContextInterceptor;

    public WebConfig(UserContextInterceptor userContextInterceptor) {
        this.userContextInterceptor = userContextInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(userContextInterceptor).addPathPatterns("/api/**");
    }

    /**
     * 只记录日志、返回 null，自身不产出响应；因此必须排在默认解析器之前，
     * 保证 ResponseStatusException / 未捕获异常在转换成响应前就被记下来。
     */
    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.add(0, new GlobalExceptionLoggingResolver());
    }
}
