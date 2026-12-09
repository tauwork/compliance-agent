package com.pcmvp.policy.structure.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 同一适用集合里的许可/禁止冲突。
 * 同级无法裁决时标 UNDETERMINED，不静默丢掉任何一边。
 */
public final class ConflictDetector {

    public static final String UNDETERMINED = "UNDETERMINED";
    public static final String RESOLVED_HIGHER_AUTHORITY = "RESOLVED_HIGHER_AUTHORITY";

    private ConflictDetector() {
    }

    public record Conflict(
            String actionKey,
            String status,
            List<String> normKeys,
            String explanation
    ) {
    }

    public static List<Conflict> detect(List<NormRecord> norms, Map<Long, Integer> authorityRank) {
        Map<String, List<NormRecord>> grouped = new LinkedHashMap<>();
        if (norms != null) {
            for (NormRecord norm : norms) {
                String key = actionKey(norm);
                if (key == null) {
                    continue;
                }
                grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(norm);
            }
        }
        List<Conflict> out = new ArrayList<>();
        for (Map.Entry<String, List<NormRecord>> entry : grouped.entrySet()) {
            List<NormRecord> group = entry.getValue();
            boolean permission = group.stream().anyMatch(n -> LeaseSemanticAnalyzer.PERMISSION.equals(n.modality()));
            boolean prohibition = group.stream().anyMatch(n -> LeaseSemanticAnalyzer.PROHIBITION.equals(n.modality()));
            if (!permission || !prohibition) {
                continue;
            }
            int top = group.stream()
                    .mapToInt(n -> authorityRank.getOrDefault(n.policyId(), 0))
                    .max()
                    .orElse(0);
            boolean topHasPermission = group.stream()
                    .filter(n -> authorityRank.getOrDefault(n.policyId(), 0) == top)
                    .anyMatch(n -> LeaseSemanticAnalyzer.PERMISSION.equals(n.modality()));
            boolean topHasProhibition = group.stream()
                    .filter(n -> authorityRank.getOrDefault(n.policyId(), 0) == top)
                    .anyMatch(n -> LeaseSemanticAnalyzer.PROHIBITION.equals(n.modality()));
            List<String> keys = group.stream().map(NormRecord::normKey).toList();
            if (topHasPermission && topHasProhibition) {
                out.add(new Conflict(entry.getKey(), UNDETERMINED, keys,
                        "同一效力层级同时存在许可和禁止，不自动取舍，转人工"));
            } else {
                out.add(new Conflict(entry.getKey(), RESOLVED_HIGHER_AUTHORITY, keys,
                        "较高效力层级只保留一种情态；较低层级的相反 norm 仍留在记录里，不静默删除"));
            }
        }
        return out;
    }

    static String actionKey(NormRecord norm) {
        String text = norm.evidenceText() == null ? "" : norm.evidenceText();
        if (text.contains("单一来源")) {
            return "single_source";
        }
        if (text.contains("查封")) {
            return "seized";
        }
        if (text.contains("评估价")) {
            return "rent_floor";
        }
        if (text.contains("不得超过") && text.contains("年")) {
            return "term_cap";
        }
        return null;
    }
}
