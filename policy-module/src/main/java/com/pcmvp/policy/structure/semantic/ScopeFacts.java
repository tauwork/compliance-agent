package com.pcmvp.policy.structure.semantic;

import java.time.LocalDate;

/** 适用性判断用的事实。先过滤适用范围，再谈冲突。 */
public record ScopeFacts(
        String subjectType,
        String propertyType,
        String transaction,
        String jurisdiction,
        LocalDate asOf
) {
}
