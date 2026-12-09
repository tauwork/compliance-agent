package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.RuleVersion;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

/** 选择某条规则在 asOf 时点应执行的 DSL。没有 active 版本就用 rule.dsl。 */
public final class RuleVersionSelector {

    private RuleVersionSelector() {
    }

    public static String effectiveDsl(String draftDsl, List<RuleVersion> versions, LocalDateTime asOf) {
        if (versions == null || versions.isEmpty() || asOf == null) {
            return draftDsl;
        }
        return versions.stream()
                .filter(version -> version != null && "active".equalsIgnoreCase(version.getStatus()))
                .filter(version -> covers(version, asOf))
                .max(Comparator.comparingInt(version -> version.getVersionNo() == null ? 0 : version.getVersionNo()))
                .map(RuleVersion::getDsl)
                .filter(dsl -> dsl != null && !dsl.isBlank())
                .orElse(draftDsl);
    }

    static boolean covers(RuleVersion version, LocalDateTime asOf) {
        if (version.getEffectiveFrom() != null && asOf.isBefore(version.getEffectiveFrom())) {
            return false;
        }
        return version.getEffectiveTo() == null || asOf.isBefore(version.getEffectiveTo());
    }
}
