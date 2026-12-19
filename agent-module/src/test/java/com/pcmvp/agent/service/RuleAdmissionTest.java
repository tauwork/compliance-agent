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
        Rule published = rule(1L, 10L, "published", true, false, "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        Rule incoming = rule(null, 10L, "draft", true, false, "[{\"value\":\"SEIZED\",\"op\":\"eq\",\"field\":\"property_status\"}]");
        RuleAdmission.Result result = RuleAdmission.classify(16, null, List.of(incoming), List.of(published),
                Set.of(), Set.of(), Map.of(10L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty());
        assertTrue(result.decisions().isEmpty());
    }

    @Test
    void anotherClauseBecomesMergeCandidateDraft() {
        Rule published = rule(1L, 10L, "published", true, false, "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        published.setItemId(100L);
        Rule incoming = rule(null, 11L, "draft", true, false, "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        incoming.setItemId(200L);
        incoming.setClauseRef("第七条");
        RuleAdmission.Result result = RuleAdmission.classify(16, null, List.of(incoming), List.of(published),
                Set.of(), Set.of(), Map.of(10L, 16L, 11L, 16L), (a, b) -> "本文档");
        assertEquals(1, result.toInsert().size(), "同标准的另一个出处落草稿，进入待合并");
        assertEquals("new_rule", result.decisions().get(0).type());
    }

    @Test
    void existingSourceIsSkippedSilently() {
        Rule published = rule(1L, 10L, "published", true, false, "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        published.setItemId(100L);
        Rule incoming = rule(null, 11L, "draft", true, false, "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        incoming.setItemId(200L);
        RuleAdmission.Result result = RuleAdmission.classify(16, null, List.of(incoming), List.of(published),
                Set.of(), Set.of(RuleAdmission.sourceKey(1L, 16L, 11L)),
                Map.of(10L, 16L, 11L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty(), "该(政策, 条款)已是规则来源，重新拆分不再生成草稿");
        assertTrue(result.decisions().isEmpty(), "不再生成补充依据待办");
    }

    @Test
    void changedStandardIsAnUpdateNotASecondRule() {
        Rule published = rule(1L, 10L, "published", true, true, "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60}]");
        published.setItemId(100L);
        Rule incoming = rule(null, 10L, "draft", true, false, "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]");
        incoming.setItemId(100L);
        RuleAdmission.Result result = RuleAdmission.classify(16, null, List.of(incoming), List.of(published),
                Set.of(), Set.of(), Map.of(10L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty());
        assertEquals("update", result.decisions().get(0).type());
    }

    @Test
    void rememberedRejectionDropsTheDraft() {
        Rule incoming = rule(null, 10L, "draft", true, false, "[{\"field\":\"property_status\",\"op\":\"eq\",\"value\":\"SEIZED\"}]");
        String rejected = com.pcmvp.rule.service.RuleCanonical.fingerprint("reject", "",
                com.pcmvp.rule.service.RuleCanonical.of(incoming.getDsl()), "红");
        RuleAdmission.Result result = RuleAdmission.classify(16, null, List.of(incoming), List.of(),
                Set.of(rejected), Set.of(), Map.of(10L, 16L), (a, b) -> "本文档");
        assertTrue(result.toInsert().isEmpty());
        assertTrue(result.decisions().isEmpty());
    }

    @Test
    void sameConflictFromDifferentPoliciesGetDistinctReviews() {
        // 回归（D-8-16 孤儿草稿）：两个政策对同一已发布规则产生同 canon 同级别组合的冲突时，
        // fingerprint 必须按条款项区分，否则先入库政策占用全局指纹、后入库政策的
        // 冲突待办被 replacePending 跳过，草稿已插入却无待办。
        Rule published = rule(1L, 10L, "published", true, false, "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]");
        published.setItemId(53L);
        Rule first = rule(null, 20L, "draft", false, true, "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]");
        first.setItemId(488L);
        Rule second = rule(null, 30L, "draft", false, true, "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]");
        second.setItemId(571L);

        RuleAdmission.Result firstResult = RuleAdmission.classify(7, null, List.of(first), List.of(published),
                Set.of(), Set.of(), Map.of(20L, 7L, 10L, 1L), (a, b) -> "跨政策");
        RuleAdmission.Result secondResult = RuleAdmission.classify(8, null, List.of(second), List.of(published),
                Set.of(), Set.of(), Map.of(30L, 8L, 10L, 1L), (a, b) -> "跨政策");

        assertEquals(1, firstResult.decisions().size());
        assertEquals(1, secondResult.decisions().size());
        assertEquals("conflict", firstResult.decisions().get(0).type());
        assertEquals("conflict", secondResult.decisions().get(0).type());
        assertTrue(!firstResult.decisions().get(0).fingerprint().equals(secondResult.decisions().get(0).fingerprint()),
                "跨政策同名冲突必须各自生成待办指纹");
        assertEquals(1, firstResult.toInsert().size());
        assertEquals(1, secondResult.toInsert().size());
    }

    @Test
    void existingPublishedPairsDoNotEmitCoverageOnUnrelatedDecompose() {
        Rule wide = rule(1L, 10L, "published", true, true, "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        wide.setItemId(100L);
        Rule narrow = rule(2L, 20L, "published", true, true,
                "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]");
        narrow.setItemId(200L);
        Rule incoming = rule(null, 30L, "draft", true, true, "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]");
        incoming.setItemId(300L);

        RuleAdmission.Result result = RuleAdmission.classify(5, null, List.of(incoming), List.of(wide, narrow),
                Set.of(), Set.of(), Map.of(10L, 1L, 20L, 3L, 30L, 5L), (a, b) -> "本文档");

        assertTrue(result.decisions().stream().noneMatch(d -> "coverage".equals(d.type())),
                "历史已发布规则之间的覆盖关系不应在无关政策重拆时生成待办");
    }

    @Test
    void incomingDraftCoveredByPublishedRuleStillEmitsCoverage() {
        Rule published = rule(1L, 10L, "published", true, true, "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        published.setItemId(100L);
        Rule incoming = rule(null, 30L, "draft", true, true,
                "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]");
        incoming.setItemId(300L);
        incoming.setClauseRef("一、");

        RuleAdmission.Result result = RuleAdmission.classify(5, null, List.of(incoming), List.of(published),
                Set.of(), Set.of(), Map.of(10L, 5L, 30L, 5L), (a, b) -> "本文档");

        assertEquals(1, result.decisions().stream().filter(d -> "coverage".equals(d.type())).count());
    }

    private static Rule rule(Long id, Long clauseId, String status, boolean enabled, boolean reviewRequired, String dsl) {
        Rule rule = new Rule();
        rule.setId(id);
        rule.setClauseId(clauseId);
        rule.setStatus(status);
        rule.setEnabled(enabled);
        rule.setReviewRequired(reviewRequired);
        rule.setDsl(dsl);
        rule.setName("规则");
        return rule;
    }
}
