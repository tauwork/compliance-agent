package com.pcmvp.policy.overlay;

import com.pcmvp.rule.domain.Rule;

import java.util.List;

/**
 * 公共/公司分层叠加的执行单元（纯数据，不落库）。
 */
public record OverlayUnit(
        String obligationKey,
        String branchKey,
        Rule executionRule,
        String tier,
        String ownerCompanyKey,
        Rule baselineRule,
        String baselineRelation,
        List<Rule> sourceRules,
        List<SuppressedOverlay> suppressedOverlays) {

    public static final String NO_BASELINE = "NO_BASELINE";
    public static final String STRICTER = "STRICTER";
    public static final String EQUAL = "EQUAL";

    public OverlayUnit {
        sourceRules = sourceRules == null ? List.of() : List.copyOf(sourceRules);
        suppressedOverlays = suppressedOverlays == null ? List.of() : List.copyOf(suppressedOverlays);
        baselineRelation = baselineRelation == null ? NO_BASELINE : baselineRelation;
    }
}
