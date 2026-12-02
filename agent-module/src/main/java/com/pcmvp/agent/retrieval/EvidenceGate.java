package com.pcmvp.agent.retrieval;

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
        String mode = props.normalizedGateMode();
        if ("off".equals(mode)) {
            return new Decision(false, "off", mode);
        }
        double coverageThreshold = 0.67;
        boolean lowCoverage = f.coverage() < coverageThreshold;
        boolean noPhrase = !f.phraseHit();
        boolean intentUnmatchable = !props.isGateRequireIntentUnmatchable() || f.intentUnmatchable();
        boolean lowRerank = rerankScore != null && rerankScore < props.getGateThreshold();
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
