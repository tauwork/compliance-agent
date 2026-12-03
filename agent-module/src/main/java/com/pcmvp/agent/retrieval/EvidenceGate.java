package com.pcmvp.agent.retrieval;

import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * EvidenceGate：先以 shadow 跑（只记录 gate_reason，不拦截），看分布后再 on。
 * <pre>
 * reject if coverage &lt; 0.67
 *        and phrase_hit == false
 *        and intent_term_unmatchable == true
 *        and rerank_score &lt; threshold
 * </pre>
 */
@Component
public class EvidenceGate {

    private static final Logger log = LoggerFactory.getLogger(EvidenceGate.class);

    public record Decision(boolean reject, String reason, String gateMode) {
    }

    private final SearchProperties props;

    public EvidenceGate(SearchProperties props) {
        this.props = props;
    }

    public Decision decide(SearchFeatures f, Double rerankScore) {
        return decide(f, rerankScore, SearchParams.of(props));
    }

    /**
     * 带参数版本：E5（gate=shadow）/ E6（gate=on）的差别只在这三个值上，
     * 若这里仍读单例，两档的 gateReason 与 reject 结果会完全一致 —— 看起来跑了两遍，实际一遍。
     *
     * <p>{@code coverageThreshold = 0.67} <b>不是配置项</b>（{@code SearchProperties} 里没有这个字段，
     * {@code EvalTierService.ALLOWED_ORDER} 里也没有），保持字面量。要做覆盖度消融，
     * 得先把它提升成 {@code SearchProperties} 的字段并进白名单，那是另一批改动。
     */
    public Decision decide(SearchFeatures f, Double rerankScore, SearchParams params) {
        String mode = params.normalizedGateMode();
        if ("off".equals(mode)) {
            return new Decision(false, "off", mode);
        }
        double coverageThreshold = 0.67;
        boolean lowCoverage = f.coverage() < coverageThreshold;
        boolean noPhrase = !f.phraseHit();
        boolean intentUnmatchable = !params.gateRequireIntentUnmatchable() || f.intentUnmatchable();
        boolean lowRerank = rerankScore != null && rerankScore < params.gateThreshold();
        boolean trigger = lowCoverage && noPhrase && intentUnmatchable && lowRerank;
        String reason = "coverage=" + fmt(f.coverage())
                + ",phrase=" + f.phraseHit()
                + ",intentUnmatchable=" + f.intentUnmatchable()
                + ",rerank=" + (rerankScore == null ? "null" : fmt(rerankScore));
        if (!trigger) {
            return new Decision(false, reason, mode);
        }
        if ("shadow".equals(mode)) {
            log.info("evidence gate shadow: would reject ({})", reason);
            return new Decision(false, "shadow:" + reason, mode);
        }
        log.info("evidence gate reject ({})", reason);
        return new Decision(true, "reject:" + reason, mode);
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v);
    }
}
