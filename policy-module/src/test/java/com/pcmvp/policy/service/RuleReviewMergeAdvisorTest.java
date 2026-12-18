package com.pcmvp.policy.service;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.service.ContentEquivalence;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 审核合并建议分池：公共只对公共、公司只对同公司，跨层不产生 merge_into。 */
class RuleReviewMergeAdvisorTest {

    private static final String AREA_5000 =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_3000_GT =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";

    private final RuleMapper rules = mock(RuleMapper.class);
    private final ClauseMapper clauses = mock(ClauseMapper.class);
    private final RuleReviewMergeAdvisor advisor = new RuleReviewMergeAdvisor(rules, clauses);

    private static Clause clause(long id) {
        Clause c = new Clause();
        c.setId(id);
        c.setPolicyId(1L);
        c.setTitle("集体资产对外招租");
        c.setContent("正文");
        return c;
    }

    private static Rule rule(long id, String code, String tier, String owner,
                             String status, String dsl) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setName(code + " 规则");
        r.setScenario("lease");
        r.setLeaseSegment("COLLECTIVE");
        r.setTier(tier);
        r.setOwnerCompanyKey(owner);
        r.setStatus(status);
        r.setEnabled("published".equals(status));
        r.setDsl(dsl);
        r.setReviewRequired(true);
        r.setClauseId(11L);
        return r;
    }

    private static Map<String, Object> item(Long draftRuleId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("decisionType", "new_rule");
        m.put("draftRuleId", draftRuleId);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mergeOf(Map<String, Object> item) {
        return (Map<String, Object>) item.get("merge");
    }

    private void stub(List<Rule> all) {
        when(rules.selectList(isNull())).thenReturn(all);
        when(clauses.selectBatchIds(anyCollection())).thenReturn(List.of(clause(11L)));
    }

    @Test
    void draftsOfDifferentCompaniesAndPublishedPublicAreNotMergeCandidates() {
        Rule pub = rule(100L, "D-1-2", "PUBLIC", null, "published", AREA_5000);
        Rule companyA = rule(1L, "D-5-11", "COMPANY", "众冠", "draft", AREA_5000);
        Rule companyB = rule(2L, "D-6-11", "COMPANY", "甲", "draft", AREA_5000);
        stub(List.of(pub, companyA, companyB));

        List<Map<String, Object>> items = new ArrayList<>(List.of(item(1L), item(2L)));
        advisor.annotate(items);

        for (Map<String, Object> item : items) {
            Map<String, Object> merge = mergeOf(item);
            assertNotNull(merge);
            assertEquals(false, merge.get("mergeable"));
            assertNull(merge.get("kind"));
            assertNull(merge.get("candidate"));
            assertEquals(1, merge.get("familySize"));
            assertEquals("approve", merge.get("defaultAction"));
        }
    }

    @Test
    void truncatedClauseTitleStillGroupsSameObligationDrafts() {
        Clause truncated = new Clause();
        truncated.setId(11L);
        truncated.setPolicyId(1L);
        truncated.setTitle("在确认承租人之日起30日内，集体企业应当与承租人签订书面租赁");
        truncated.setContent("在确认承租人之日起30日内，集体企业应当与承租人签订书面租赁合同，主要内容包括但不限于：");
        Clause full = new Clause();
        full.setId(71L);
        full.setPolicyId(3L);
        full.setTitle("在确认承租人之日起30日内，公司应当与承租人签订书面租赁合同");
        full.setContent("在确认承租人之日起30日内，公司应当与承租人签订书面租赁合同，主要内容包括但不限于：");
        String dsl = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"租赁期限\"}]";
        Rule draft1 = rule(1L, "D-1-28", "PUBLIC", null, "draft", dsl);
        draft1.setClauseId(11L);
        draft1.setReviewRequired(false);
        Rule draft2 = rule(2L, "D-3-33", "PUBLIC", null, "draft", dsl);
        draft2.setClauseId(71L);
        draft2.setReviewRequired(false);
        when(rules.selectList(isNull())).thenReturn(List.of(draft1, draft2));
        when(clauses.selectBatchIds(anyCollection())).thenReturn(List.of(truncated, full));

        List<Map<String, Object>> items = new ArrayList<>(List.of(item(1L), item(2L)));
        advisor.annotate(items);

        Map<String, Object> merge = mergeOf(items.get(0));
        assertEquals(true, merge.get("mergeable"));
        assertEquals("DRAFT_GROUP", merge.get("kind"));
        assertEquals(2, merge.get("groupSize"));
        assertEquals("CONTRACT", merge.get("stage"));
    }

    @Test
    void contentEquivalentDraftsEnterPendingMergeOnlyWithResolver() {
        Clause truncated = new Clause();
        truncated.setId(11L);
        truncated.setPolicyId(1L);
        truncated.setTitle("在确认承租人之日起30日内，集体企业应当与承租人签订书面租赁");
        truncated.setContent("在确认承租人之日起30日内，集体企业应当与承租人签订书面租赁合同，主要内容包括但不限于：");
        Clause full = new Clause();
        full.setId(71L);
        full.setPolicyId(3L);
        full.setTitle("在确认承租人之日起30日内，公司应当与承租人签订书面租赁合同");
        full.setContent("在确认承租人之日起30日内，公司应当与承租人签订书面租赁合同，主要内容包括但不限于：");
        String asset = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"资产现状\"}]";
        String property = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"财产现状\"}]";
        Rule draft1 = rule(1L, "D-3-31", "PUBLIC", null, "draft", asset);
        draft1.setClauseId(71L);
        draft1.setReviewRequired(false);
        Rule draft2 = rule(2L, "D-1-26", "PUBLIC", null, "draft", property);
        draft2.setClauseId(11L);
        draft2.setReviewRequired(false);
        when(rules.selectList(isNull())).thenReturn(List.of(draft1, draft2));
        when(clauses.selectBatchIds(anyCollection())).thenReturn(List.of(truncated, full));

        List<Map<String, Object>> plainItems = new ArrayList<>(List.of(item(1L), item(2L)));
        advisor.annotate(plainItems);
        assertEquals(false, mergeOf(plainItems.get(0)).get("mergeable"));
        assertEquals("OBLIGATION_BRANCHES", mergeOf(plainItems.get(0)).get("kind"));

        advisor.setContentEquivalence(new ContentEquivalence() {
            @Override
            public boolean equivalent(String material, String leftContent, String rightContent) {
                return true;
            }
        });
        List<Map<String, Object>> equivalentItems = new ArrayList<>(List.of(item(1L), item(2L)));
        advisor.annotate(equivalentItems);

        Map<String, Object> merge = mergeOf(equivalentItems.get(0));
        assertEquals(true, merge.get("mergeable"));
        assertEquals("DRAFT_GROUP", merge.get("kind"));
        assertEquals(2, merge.get("groupSize"));
        assertEquals("merge_group", merge.get("defaultAction"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sameCompanyDraftsGroupAndPublicDraftUsesPublicPublishedAsCandidate() {
        Rule pub = rule(100L, "D-1-2", "PUBLIC", null, "published", AREA_5000);
        Rule companyPub = rule(200L, "D-5-10", "COMPANY", "众冠", "published", AREA_3000_GT);
        Rule companyDraft1 = rule(1L, "D-5-11", "COMPANY", "众冠", "draft", AREA_5000);
        Rule companyDraft2 = rule(2L, "D-5-12", "COMPANY", "众冠", "draft", AREA_5000);
        Rule publicDraft = rule(3L, "D-1-3", "PUBLIC", null, "draft", AREA_5000);
        stub(List.of(pub, companyPub, companyDraft1, companyDraft2, publicDraft));

        List<Map<String, Object>> items =
                new ArrayList<>(List.of(item(1L), item(2L), item(3L)));
        advisor.annotate(items);

        Map<String, Object> merge1 = mergeOf(items.get(0));
        assertEquals(true, merge1.get("mergeable"));
        assertEquals("DRAFT_GROUP", merge1.get("kind"));
        assertEquals("merge_group", merge1.get("defaultAction"));
        assertEquals(2, merge1.get("groupSize"));
        assertEquals(1L, merge1.get("keeperRuleId"));
        Map<String, Object> candidate1 = (Map<String, Object>) merge1.get("candidate");
        assertEquals(200L, candidate1.get("id"));

        Map<String, Object> merge3 = mergeOf(items.get(2));
        assertNotEquals("DRAFT_GROUP", merge3.get("kind"));
        assertEquals("PUBLISHED", merge3.get("kind"));
        assertEquals("merge_into", merge3.get("defaultAction"));
        assertEquals("EQUAL", merge3.get("relation"));
        Map<String, Object> candidate3 = (Map<String, Object>) merge3.get("candidate");
        assertEquals(100L, candidate3.get("id"));
        assertTrue(((List<?>) merge3.get("groupRuleIds")).contains(3L));
    }
}
