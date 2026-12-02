package com.pcmvp.agent.chat;

import com.pcmvp.agent.retrieval.RetrievalTimings;

/**
 * 一次问答的分段耗时（毫秒）。
 * <p>{@code chatTotalMs} 是服务层总耗时；{@code otherMs} 是未归入显式阶段的部分。
 * <p>只有请求显式开启计时调试时才写入响应，避免改变现有 API 的常规返回体。
 */
public record ChatTimings(
        double chatTotalMs,
        double historyMs,
        double retrievalMs,
        double contextMs,
        double llmMs,
        double persistenceMs,
        double otherMs,
        String retrievalMode,
        String gateReason,
        RetrievalTimings retrieval
) {

    public static ChatTimings of(double chatTotalMs, double historyMs, double retrievalMs,
                                 double contextMs, double llmMs, double persistenceMs,
                                 String retrievalMode, String gateReason,
                                 RetrievalTimings retrieval) {
        RetrievalTimings details = retrieval == null ? RetrievalTimings.empty() : retrieval;
        double accounted = historyMs + retrievalMs + contextMs + llmMs + persistenceMs;
        double other = Math.max(0.0, chatTotalMs - accounted);
        return new ChatTimings(round(chatTotalMs), round(historyMs), round(retrievalMs),
                round(contextMs), round(llmMs), round(persistenceMs), round(other),
                retrievalMode, gateReason, details);
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
