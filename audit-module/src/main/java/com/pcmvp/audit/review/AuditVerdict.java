package com.pcmvp.audit.review;

import com.pcmvp.rule.model.RuleHit;

import java.util.List;

/** 冻结的判定。hitsJson 是给用户看的表达，不反向改变 result。 */
public record AuditVerdict(
        String result,
        String hitsJson,
        List<RuleHit> hits,
        String factSnapshot,
        List<String> gaps,
        List<String> coverage,
        List<Long> policyIds) {

    public boolean red() {
        return "RED".equals(result);
    }
}
