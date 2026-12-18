package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleReview;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleReviewMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 审核侧止血：跨层/跨公司禁止 merge_into、replace、merge-drafts 与 coverage 建议，发布继承层级归属。 */
class RuleReviewServiceLayerTest {

    private static final String AREA_5000 =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";

    private final RuleReviewMapper reviews = mock(RuleReviewMapper.class);
    private final RuleMapper rules = mock(RuleMapper.class);
    private final RuleSourceMapper sources = mock(RuleSourceMapper.class);
    private final DroolsEvalService eval = mock(DroolsEvalService.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ReviewMergeAdvisor> advisor = mock(ObjectProvider.class);
    private final RuleReviewService service =
            new RuleReviewService(reviews, rules, sources, eval, advisor);

    @BeforeEach
    void stubSources() {
        when(sources.selectList(any())).thenReturn(List.of());
        when(sources.update(any(), any())).thenReturn(0);
        when(reviews.updateById(any(RuleReview.class))).thenReturn(1);
        when(rules.updateById(any(Rule.class))).thenReturn(1);
    }

    private static Rule rule(long id, String tier, String owner, String status, String dsl) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode("R-" + id);
        r.setName("规则" + id);
        r.setScenario("lease");
        r.setLeaseSegment("COLLECTIVE");
        r.setTier(tier);
        r.setOwnerCompanyKey(owner);
        r.setStatus(status);
        r.setEnabled("published".equals(status));
        r.setEffective("published".equals(status) ? Boolean.TRUE : null);
        r.setReviewRequired(true);
        r.setCheckHint("请核实");
        r.setDsl(dsl);
        return r;
    }

    private static RuleReview review(long id, String decisionType, Long publishedRuleId,
                                     Long draftRuleId, Long otherRuleId) {
        RuleReview row = new RuleReview();
        row.setId(id);
        row.setDecisionType(decisionType);
        row.setStatus("pending");
        row.setScenario("lease");
        row.setPublishedRuleId(publishedRuleId);
        row.setDraftRuleId(draftRuleId);
        row.setOtherRuleId(otherRuleId);
        return row;
    }

    @Test
    void mergeDraftsRejectsCrossLayerCompanyRules() {
        Rule keeper = rule(1L, "COMPANY", "众冠", "draft", AREA_5000);
        Rule absorbed = rule(2L, "COMPANY", "甲", "draft", AREA_5000);
        when(rules.selectById(1L)).thenReturn(keeper);
        when(rules.selectById(2L)).thenReturn(absorbed);
        when(reviews.selectOne(any())).thenReturn(null);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.mergeDrafts(1L, List.of(2L)));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("跨层规则不能合并"));
        verify(rules, never()).updateById(any(Rule.class));
    }

    @Test
    void resolveMergeIntoRejectsCompanyDraftIntoPublicTarget() {
        Rule draft = rule(1L, "COMPANY", "众冠", "draft", AREA_5000);
        Rule target = rule(100L, "PUBLIC", null, "published", AREA_5000);
        RuleReview row = review(10L, "new_rule", null, 1L, null);
        when(reviews.selectById(10L)).thenReturn(row);
        when(rules.selectById(1L)).thenReturn(draft);
        when(rules.selectById(100L)).thenReturn(target);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.resolve(10L, "merge_into", 100L));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("跨层规则不能合并"));
        verify(rules, never()).updateById(any(Rule.class));
    }

    @Test
    void resolveReplaceRejectsCrossLayerTarget() {
        Rule draft = rule(1L, "COMPANY", "甲", "draft", AREA_5000);
        Rule target = rule(100L, "COMPANY", "众冠", "published", AREA_5000);
        RuleReview row = review(11L, "new_rule", null, 1L, null);
        when(reviews.selectById(11L)).thenReturn(row);
        when(rules.selectById(1L)).thenReturn(draft);
        when(rules.selectById(100L)).thenReturn(target);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.resolve(11L, "replace_published", 100L));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("跨层规则不能合并"));
        verify(rules, never()).updateById(any(Rule.class));
    }

    @Test
    void resolveCoverageRejectsCrossLayerMerge() {
        Rule target = rule(100L, "PUBLIC", null, "published", AREA_5000);
        Rule narrower = rule(2L, "COMPANY", "众冠", "published", AREA_5000);
        RuleReview row = review(20L, "coverage", 100L, null, 2L);
        when(reviews.selectById(20L)).thenReturn(row);
        when(rules.selectById(100L)).thenReturn(target);
        when(rules.selectById(2L)).thenReturn(narrower);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.resolve(20L, "merge_into", 100L));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertTrue(ex.getReason().contains("跨层规则不能合并"));
        verify(rules, never()).updateById(any(Rule.class));
    }

    @Test
    void coverageListSuggestsMergeOnlyForSameLayer() {
        Rule wider = rule(100L, "PUBLIC", null, "published", AREA_5000);
        Rule companyNarrower = rule(2L, "COMPANY", "众冠", "published", AREA_5000);
        Rule publicNarrower = rule(3L, "PUBLIC", null, "published", AREA_5000);
        when(rules.selectById(100L)).thenReturn(wider);
        when(rules.selectById(2L)).thenReturn(companyNarrower);
        when(rules.selectById(3L)).thenReturn(publicNarrower);
        RuleReview crossLayer = review(20L, "coverage", 100L, null, 2L);
        RuleReview sameLayer = review(21L, "coverage", 100L, null, 3L);
        when(reviews.selectList(any())).thenReturn(List.of(crossLayer, sameLayer));

        List<Map<String, Object>> items = service.list(null, null);

        assertEquals(2, items.size());
        assertNull(items.get(0).get("merge"));
        @SuppressWarnings("unchecked")
        Map<String, Object> merge = (Map<String, Object>) items.get(1).get("merge");
        assertNotNull(merge);
        assertEquals("merge_into", merge.get("defaultAction"));
        @SuppressWarnings("unchecked")
        Map<String, Object> candidate = (Map<String, Object>) merge.get("candidate");
        assertEquals(100L, candidate.get("id"));
    }

    @Test
    void mergeDraftsAcceptsContentEquivalentRules() {
        String asset = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"资产现状\"}]";
        String property = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"财产现状\"}]";
        Rule keeper = rule(1L, "PUBLIC", null, "draft", asset);
        Rule absorbed = rule(2L, "PUBLIC", null, "draft", property);
        when(rules.selectById(1L)).thenReturn(keeper);
        when(rules.selectById(2L)).thenReturn(absorbed);
        when(reviews.selectOne(any())).thenReturn(null);
        service.setContentEquivalence(new ContentEquivalence() {
            @Override
            public boolean equivalent(String material, String leftContent, String rightContent) {
                return true;
            }
        });

        Map<String, Object> out = service.mergeDrafts(1L, List.of(2L));

        assertEquals(1, out.get("changed"));
        assertEquals("merged", absorbed.getStatus());
        assertEquals(1L, absorbed.getMergedInto());
    }

    @Test
    void publishInheritsCompanyLayerFromTierResolver() {
        Rule draft = rule(1L, "COMPANY", null, "draft", AREA_5000);
        draft.setTier(null);
        draft.setOwnerCompanyKey(null);
        RuleReview row = review(10L, "new_rule", null, 1L, null);
        row.setCheckHint("请核实是否违规");
        when(reviews.selectById(10L)).thenReturn(row);
        when(rules.selectById(1L)).thenReturn(draft);
        service.setTierResolver(rule -> "众冠");

        service.resolve(10L, "approve", null);

        assertEquals("COMPANY", draft.getTier());
        assertEquals("众冠", draft.getOwnerCompanyKey());
        assertEquals("published", draft.getStatus());
        assertEquals(true, draft.getEnabled());
        verify(rules).updateById(draft);
    }

    @Test
    void publishWithoutOwnerInheritsPublicLayer() {
        Rule draft = rule(1L, "PUBLIC", null, "draft", AREA_5000);
        draft.setTier(null);
        draft.setOwnerCompanyKey(null);
        RuleReview row = review(10L, "new_rule", null, 1L, null);
        row.setCheckHint("请核实是否违规");
        when(reviews.selectById(10L)).thenReturn(row);
        when(rules.selectById(1L)).thenReturn(draft);
        service.setTierResolver(rule -> null);

        service.resolve(10L, "approve", null);

        assertEquals("PUBLIC", draft.getTier());
        assertNull(draft.getOwnerCompanyKey());
        assertEquals("published", draft.getStatus());
    }
}
