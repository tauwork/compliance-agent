package com.pcmvp.policy.structure.semantic;

import java.time.LocalDate;
import java.util.List;

/** 一份政策的适用范围。规则默认继承它，不在每条规则上再抄一份。 */
public record PolicyScope(
        long policyId,
        String name,
        String authorityLevel,
        int authorityRank,
        String jurisdiction,
        List<String> covers,
        List<String> subjectScope,
        List<String> propertyScope,
        List<String> transactionScope,
        LocalDate effectDate,
        LocalDate expireDate
) {
}
