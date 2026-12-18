package com.pcmvp.policy.overlay;

import com.pcmvp.rule.domain.Rule;

/**
 * 被压制的公司规则（宽于公共底线）：不参与判定，只用于治理/审核提示。
 */
public record SuppressedOverlay(
        Rule rule,
        String ownerCompanyKey,
        String relation,
        String anomaly) {

    public static final String WIDER_THAN_PUBLIC_BASELINE = "WIDER_THAN_PUBLIC_BASELINE";
}
