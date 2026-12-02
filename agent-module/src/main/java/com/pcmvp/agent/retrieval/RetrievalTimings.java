package com.pcmvp.agent.retrieval;

/**
 * 单次召回的阶段耗时（毫秒）。
 * <p>字段是嵌套口径：{@code totalMs} 包含各阶段，不能把子项相加后再与它比较。
 * <p>由 {@link Builder} 在一次请求内顺序打点，禁止跨请求复用。
 */
public record RetrievalTimings(
        double totalMs,
        double policyLoadMs,
        double tokenizeMs,
        double structuredMs,
        double lexicalMs,
        double semanticMs,
        double fusionMs,
        double chunkLoadMs,
        double featureMs,
        double rerankMs,
        double gateMs
) {

    public static RetrievalTimings empty() {
        return new RetrievalTimings(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    public RetrievalTimings withTotalMs(double total) {
        return new RetrievalTimings(round(total), policyLoadMs, tokenizeMs, structuredMs,
                lexicalMs, semanticMs, fusionMs, chunkLoadMs, featureMs, rerankMs, gateMs);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 请求内顺序计时器；每次 lap 只结算当前阶段。 */
    public static final class Builder {
        private final long startNs = System.nanoTime();
        private long lastNs = startNs;
        private double policyLoadMs;
        private double tokenizeMs;
        private double structuredMs;
        private double lexicalMs;
        private double semanticMs;
        private double fusionMs;
        private double chunkLoadMs;
        private double featureMs;
        private double rerankMs;
        private double gateMs;

        private Builder() {
        }

        public Builder lapPolicyLoad() {
            policyLoadMs = lap();
            return this;
        }

        public Builder lapTokenize() {
            tokenizeMs = lap();
            return this;
        }

        public Builder lapStructured() {
            structuredMs = lap();
            return this;
        }

        public Builder lapLexical() {
            lexicalMs = lap();
            return this;
        }

        public Builder lapSemantic() {
            semanticMs = lap();
            return this;
        }

        public Builder lapFusion() {
            fusionMs = lap();
            return this;
        }

        public Builder lapChunkLoad() {
            chunkLoadMs = lap();
            return this;
        }

        public Builder lapFeatures() {
            featureMs = lap();
            return this;
        }

        public Builder lapRerank() {
            rerankMs = lap();
            return this;
        }

        public Builder lapGate() {
            gateMs = lap();
            return this;
        }

        public RetrievalTimings build() {
            double totalMs = (System.nanoTime() - startNs) / 1_000_000.0;
            return new RetrievalTimings(round(totalMs), policyLoadMs, tokenizeMs, structuredMs,
                    lexicalMs, semanticMs, fusionMs, chunkLoadMs, featureMs, rerankMs, gateMs);
        }

        private double lap() {
            long now = System.nanoTime();
            double elapsedMs = (now - lastNs) / 1_000_000.0;
            lastNs = now;
            return round(elapsedMs);
        }
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
