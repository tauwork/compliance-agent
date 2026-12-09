package com.pcmvp.agent.service;

import com.pcmvp.rule.domain.Rule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleAdmissionTest {

    @Test
    void samePublishedStandardDoesNotCreateAnotherDraft() {
        Rule published = rule(1L, 10L, "published", true, "红", "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        Rule incoming = rule(null, 10L, "draft", true, "红", "[{\"value\":\"SEIZED\",\"op\":\"eq\",\"field\":\"property_status\"}]");
        RuleAdmission.Result result = RuleAdmission.classify(16, List.of(incoming), List.of(published),
                Set.of(), Map.of(10L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty());
        assertTrue(result.decisions().isEmpty());
    }

    @Test
    void anotherClauseBecomesBasisReview() {
        Rule published = rule(1L, 10L, "published", true, "红", "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        published.setItemId(100L);
        Rule incoming = rule(null, 11L, "draft", true, "红", "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        incoming.setItemId(200L);
        incoming.setClauseRef("第七条");
        RuleAdmission.Result result = RuleAdmission.classify(16, List.of(incoming), List.of(published),
                Set.of(), Map.of(10L, 16L, 11L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty());
        assertEquals("add_basis", result.decisions().get(0).type());
    }

    @Test
    void changedStandardIsAnUpdateNotASecondRule() {
        Rule published = rule(1L, 10L, "published", true, "黄", "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60}]");
        published.setItemId(100L);
        Rule incoming = rule(null, 10L, "draft", true, "红", "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]");
        incoming.setItemId(100L);
        RuleAdmission.Result result = RuleAdmission.classify(16, List.of(incoming), List.of(published),
                Set.of(), Map.of(10L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty());
        assertEquals("update", result.decisions().get(0).type());
    }

    @Test
    void rememberedRejectionDropsTheDraft() {
        Rule incoming = rule(null, 10L, "draft", true, "红", "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        String rejected = com.pcmvp.rule.service.RuleCanonical.fingerprint("reject",
                com.pcmvp.rule.service.RuleCanonical.of(incoming.getDsl()), "红");
        RuleAdmission.Result result = RuleAdmission.classify(16, List.of(incoming), List.of(),
                Set.of(rejected), Map.of(10L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty());
        assertTrue(result.decisions().isEmpty());
    }

    private static Rule rule(Long id, Long clauseId, String status, boolean enabled, String severity, String dsl) {
        Rule rule = new Rule();
        rule.setId(id);
        rule.setClauseId(clauseId);
        rule.setStatus(status);
        rule.setEnabled(enabled);
        rule.setSeverity(severity);
        rule.setDsl(dsl);
        rule.setName("规则");
        return rule;
    }
}
