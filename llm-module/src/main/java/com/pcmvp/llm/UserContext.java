package com.pcmvp.llm;

/**
 * LLM 调用用户上下文：由 HTTP 拦截器从 X-User-Id 写入，saveLog 读取。
 * 同步链路有效；若未来引入 @Async，需要显式传递用户身份，否则读到的会是 null。
 */
public final class UserContext {

    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(Long userId) {
        if (userId == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(userId);
        }
    }

    public static Long get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
