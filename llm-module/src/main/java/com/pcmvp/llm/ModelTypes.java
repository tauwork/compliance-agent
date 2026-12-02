package com.pcmvp.llm;

import java.util.Locale;

/** 模型类型：同一张 sys_model_provider 表按类型隔离，默认项也按类型各有一个。 */
public final class ModelTypes {

    public static final String LLM = "LLM";
    public static final String EMBEDDING = "EMBEDDING";
    public static final String RERANKER = "RERANKER";

    private ModelTypes() {
    }

    public static String normalize(String type) {
        String v = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        return switch (v) {
            case EMBEDDING -> EMBEDDING;
            case RERANKER, "RERANK" -> RERANKER;
            default -> LLM;
        };
    }
}
