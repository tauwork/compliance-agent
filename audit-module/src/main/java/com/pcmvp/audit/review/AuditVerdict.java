package com.pcmvp.audit.review;

import com.pcmvp.rule.model.RuleHit;

import java.util.List;
import java.util.Map;

/**
 * 冻结的判定。hitsJson 是给用户看的表达，不反向改变 result。
 * institutionHits 是企业制度在场命中证据；overlay 仅租赁分层叠加场景有值。
 */
public record AuditVerdict(
        String result,
        String hitsJson,
        List<RuleHit> hits,
        String factSnapshot,
        List<String> gaps,
        List<String> coverage,
        List<Long> policyIds,
        List<Map<String, Object>> institutionHits,
        OverlayResult overlay) {

    public AuditVerdict {
        institutionHits = institutionHits == null ? List.of() : institutionHits;
    }

    /** 兼容旧 8 参数构造（非租赁 / 既有测试）。 */
    public AuditVerdict(String result, String hitsJson, List<RuleHit> hits, String factSnapshot,
                        List<String> gaps, List<String> coverage, List<Long> policyIds,
                        List<Map<String, Object>> institutionHits) {
        this(result, hitsJson, hits, factSnapshot, gaps, coverage, policyIds, institutionHits, null);
    }

    public boolean red() {
        return "RED".equals(result);
    }
}
