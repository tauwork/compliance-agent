package com.pcmvp.audit.review;

import com.pcmvp.policy.overlay.OverlayUnit;
import com.pcmvp.policy.overlay.SuppressedOverlay;
import com.pcmvp.rule.service.DroolsEvalService;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 租赁分层叠加判定结果（仅租赁场景产出；非租赁为 null）。
 */
public record OverlayResult(
        List<OverlayUnit> units,
        Map<String, Boolean> baselineHitByExecCode,
        Set<String> matchedUnitCodes,
        Map<String, DroolsEvalService.Outcome> outcomeByExecCode,
        Map<String, List<String>> missingByExecCode,
        List<SuppressedOverlay> anomalies) {

    public OverlayResult {
        units = units == null ? List.of() : List.copyOf(units);
        baselineHitByExecCode = baselineHitByExecCode == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(baselineHitByExecCode));
        matchedUnitCodes = matchedUnitCodes == null ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(matchedUnitCodes));
        outcomeByExecCode = outcomeByExecCode == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(outcomeByExecCode));
        Map<String, List<String>> missingCopy = new LinkedHashMap<>();
        if (missingByExecCode != null) {
            for (Map.Entry<String, List<String>> entry : missingByExecCode.entrySet()) {
                missingCopy.put(entry.getKey(), entry.getValue() == null ? List.of() : List.copyOf(entry.getValue()));
            }
        }
        missingByExecCode = Collections.unmodifiableMap(missingCopy);
        anomalies = anomalies == null ? List.of() : List.copyOf(anomalies);
    }
}
