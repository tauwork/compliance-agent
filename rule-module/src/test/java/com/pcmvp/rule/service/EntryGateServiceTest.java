package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通用入口门禁：声明式配置 + 条件匹配 + 必传槽位校验，不依赖政策/条款。 */
class EntryGateServiceTest {

    private final EntryGateService gate = new EntryGateService("classpath:entry-requirements.yml");

    @Test
    void renewalMissingContractOrPrevContractIsRejected() {
        List<String> violations = gate.check("lease", Map.of("is_renewal", true), Set.of("contract"));
        assertEquals(List.of("续租必须同时提供本次续租合同和上一次租赁合同"), violations);
        assertEquals(1, gate.check("lease", Map.of("is_renewal", true), Set.of()).size());
        assertEquals(1, gate.check("lease", Map.of("is_renewal", true), Set.of("prev_contract")).size());
    }

    @Test
    void renewalWithBothContractsPassesEvenWithoutAppraisal() {
        assertTrue(gate.check("lease", Map.of("is_renewal", true),
                Set.of("contract", "prev_contract")).isEmpty());
        assertTrue(gate.check("lease", Map.of("is_renewal", true),
                Set.of("contract", "prev_contract", "other")).isEmpty());
    }

    @Test
    void nonRenewalPassesWithoutAnyContract() {
        assertTrue(gate.check("lease", Map.of("is_renewal", false), Set.of()).isEmpty());
        // 上下文未给出 is_renewal：条件不命中，不拦截
        assertTrue(gate.check("lease", Map.of(), Set.of()).isEmpty());
    }

    @Test
    void leaseConfigSlotsIncludePrevContractAndAppraisal() {
        List<String> keys = gate.slots("lease").stream().map(EntryGateService.Slot::key).toList();
        assertTrue(keys.contains("contract"));
        assertTrue(keys.contains("prev_contract"));
        assertTrue(keys.contains("appraisal"));
        assertTrue(gate.isKnownSlot("lease", "prev_contract"));
        assertFalse(gate.isKnownSlot("lease", "nonexistent"));
    }

    @Test
    void unknownScenarioHasNoSlotsAndNoGate() {
        assertTrue(gate.slots("unknown").isEmpty());
        assertTrue(gate.check("unknown", Map.of("is_renewal", true), Set.of()).isEmpty());
    }
}
