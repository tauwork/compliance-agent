package com.pcmvp.audit.review;

import com.pcmvp.rule.model.RuleHit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** verdict 优先级：红命中 > 黄命中/待人工核查 > 通过；无规则仍 UNCONFIGURED。 */
class AuditEngineVerdictTest {

    @Test
    void redHitWins() {
        assertEquals("RED", AuditEngine.verdict(false,
                List.of(new RuleHit("D-1", "红规则", "红", 0)), List.of()));
    }

    @Test
    void redBeatsYellowAndGap() {
        assertEquals("RED", AuditEngine.verdict(false, List.of(
                new RuleHit("D-1", "红规则", "红", 0),
                new RuleHit("D-2", "黄规则", "黄", 0)),
                List.of("D-3 缺事实")));
    }

    @Test
    void yellowHitIsYellow() {
        assertEquals("YELLOW", AuditEngine.verdict(false,
                List.of(new RuleHit("D-2", "黄规则", "黄", 0)), List.of()));
    }

    @Test
    void undeterminedApplicableRuleBecomesYellow() {
        assertEquals("YELLOW", AuditEngine.verdict(false, List.of(),
                List.of("D-3 续租规则 待人工核查，缺少：原租赁合同出租面积")));
    }

    @Test
    void noHitNoGapIsPass() {
        assertEquals("PASS", AuditEngine.verdict(false, List.of(), List.of()));
    }

    @Test
    void noRulesIsUnconfigured() {
        assertEquals("UNCONFIGURED", AuditEngine.verdict(true,
                List.of(new RuleHit("D-1", "红规则", "红", 0)), List.of()));
    }
}
