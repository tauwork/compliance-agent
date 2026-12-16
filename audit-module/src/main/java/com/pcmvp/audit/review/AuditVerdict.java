package com.pcmvp.audit.review;

import com.pcmvp.rule.model.RuleHit;

import java.util.List;
import java.util.Map;

/**
 * 冻结的判定。hitsJson 是给用户看的表达，不反向改变 result。
 * institutionHits 是企业制度在场命中证据。
 */
public record AuditVerdict(
        String result,
        String hitsJson,
        List<RuleHit> hits,
        String factSnapshot,
        List<String> gaps,
        List<String> coverage,
        List<Long> policyIds,
        List<Map<String, Object>> institutionHits) {

    public AuditVerdict {
        institutionHits = institutionHits == null ? List.of() : institutionHits;
    }

    public boolean red() {
        return "RED".equals(result);
    }
}
