package com.pcmvp.policy.overlay;

import com.pcmvp.rule.domain.Rule;

/**
 * 公司规则与公共基线的关系（治理侧规则详情/异常标注用）。
 */
public record BaselineComparison(
        Rule baselineRule,
        String relation,
        String anomaly) {

    public static BaselineComparison none() {
        return new BaselineComparison(null, OverlayUnit.NO_BASELINE, null);
    }

    public boolean hasBaseline() {
        return baselineRule != null;
    }
}
