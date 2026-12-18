package com.pcmvp.policy.service;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.service.ContentEquivalence;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 规则合并止血：公共只并公共，公司只在同 owner 池内合并，不产生跨层 mergedInto。 */
class RuleMergeServiceLayerTest {

    private static final String AREA_5000 =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_3000_GT =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";

    private final RuleMapper rules = mock(RuleMapper.class);
    private final RuleSourceMapper sources = mock(RuleSourceMapper.class);
    private final ClauseMapper clauses = mock(ClauseMapper.class);
    private final PolicyMapper policies = mock(PolicyMapper.class);
    private final RuleMergeService service = new RuleMergeService(rules, sources, clauses, policies);

    private final List<Rule> updated = new ArrayList<>();
    private final List<RuleSource> insertedSources = new ArrayList<>();

    private static Rule rule(long id, String code, long clauseId, String tier, String owner,
                             String dsl) {
        Rule r = new Rule();
        r.setId(id);
        r.setCode(code);
        r.setName(code + " 规则");
        r.setClauseId(clauseId);
        r.setScenario("lease");
        r.setLeaseSegment("COLLECTIVE");
        r.setTier(tier);
        r.setOwnerCompanyKey(owner);
        r.setDsl(dsl);
        r.setReviewRequired(true);
        r.setStatus("published");
        r.setEnabled(true);
        return r;
    }

    private static Clause clause(long id, long policyId, String title) {
        Clause c = new Clause();
        c.setId(id);
        c.setPolicyId(policyId);
        c.setTitle(title);
        c.setContent("正文");
        return c;
    }

    private static Policy policy(long id, String owner) {
        Policy p = new Policy();
        p.setId(id);
        p.setTitle("政策" + id);
        p.setOwnerCompanyKey(owner);
        return p;
    }

    private Map<Long, Clause> clauseMap() {
        return Map.of(
                11L, clause(11L, 1L, "集体资产对外招租"),
                51L, clause(51L, 5L, "集体资产对外招租"),
                61L, clause(61L, 6L, "集体资产对外招租"));
    }

    private Map<Long, Policy> policyMap() {
        return Map.of(
                1L, policy(1L, null),
                5L, policy(5L, "众冠"),
                6L, policy(6L, "甲"));
    }

    private void stub() {
        Rule publicRule = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_5000);
        Rule companyWinner = rule(200L, "D-5-11", 51L, "COMPANY", "众冠", AREA_3000_GT);
        Rule companyLoser = rule(201L, "D-5-11-L", 51L, "COMPANY", "众冠", AREA_5000);
        Rule otherCompany = rule(300L, "D-6-1", 61L, "COMPANY", "甲", AREA_5000);
        List<Rule> all = List.of(publicRule, companyWinner, companyLoser, otherCompany);
        Map<Long, Clause> clauseById = clauseMap();
        Map<Long, Policy> policyById = policyMap();

        when(rules.selectList(any())).thenReturn(all);
        when(rules.updateById(any(Rule.class))).thenAnswer(inv -> {
            updated.add(inv.getArgument(0));
            return 1;
        });
        when(clauses.selectById(any())).thenAnswer(inv -> clauseById.get(inv.getArgument(0)));
        when(policies.selectById(any())).thenAnswer(inv -> policyById.get(inv.getArgument(0)));
        when(sources.selectList(any())).thenReturn(List.of());
        when(sources.selectCount(any())).thenReturn(0L);
        when(sources.insert(any(RuleSource.class))).thenAnswer(inv -> {
            insertedSources.add(inv.getArgument(0));
            return 1;
        });
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> map, String key) {
        return (List<Map<String, Object>>) map.get(key);
    }

    @Test
    void previewSeparatesCompanyPoolsByOwner() {
        stub();

        List<Map<String, Object>> plans = service.preview("lease");

        assertEquals(1, plans.size());
        List<Map<String, Object>> companies = list(plans.get(0), "companyBranches");
        assertEquals(2, companies.size());
        assertEquals(Set.of("众冠", "甲"),
                companies.stream().map(c -> c.get("ownerCompanyKey")).collect(Collectors.toSet()));
        Map<String, Object> zhongguan = companies.stream()
                .filter(c -> "众冠".equals(c.get("ownerCompanyKey"))).findFirst().orElseThrow();
        Map<String, Object> jia = companies.stream()
                .filter(c -> "甲".equals(c.get("ownerCompanyKey"))).findFirst().orElseThrow();
        List<Map<String, Object>> rows = list(zhongguan, "rules");
        assertEquals(2, rows.size());
        Set<String> relations = rows.stream().map(r -> String.valueOf(r.get("relation")))
                .collect(Collectors.toSet());
        assertTrue(relations.contains("STRICTER"));
        assertTrue(relations.contains("EQUAL"));
        Map<String, Object> winnerRow = rows.stream()
                .filter(r -> ((Map<?, ?>) r.get("rule")).get("code").equals("D-5-11"))
                .findFirst().orElseThrow();
        Map<String, Object> loserRow = rows.stream()
                .filter(r -> ((Map<?, ?>) r.get("rule")).get("code").equals("D-5-11-L"))
                .findFirst().orElseThrow();
        assertEquals(true, winnerRow.get("companyWinner"));
        assertEquals(false, loserRow.get("companyWinner"));
        assertEquals("D-5-11", loserRow.get("targetCode"));
        assertEquals("LOOSER", loserRow.get("companyRelation"));
        Map<String, Object> jiaRow = list(jia, "rules").get(0);
        assertEquals(true, jiaRow.get("companyWinner"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void applyMergesCompanyRulesOnlyWithinSameOwnerPool() {
        stub();
        Map<String, Object> plan = service.preview("lease").get(0);
        String mergeKey = String.valueOf(plan.get("mergeKey"));

        Map<String, Object> result = service.apply(new RuleMergeRequest("lease", false, List.of(
                new RuleMergeRequest.Selection("COMPANY_RULE", mergeKey, null, 201L),
                new RuleMergeRequest.Selection("COMPANY_RULE", mergeKey, null, 300L))));

        assertEquals(false, result.get("dryRun"));
        assertEquals(Set.of(201L, 300L),
                updated.stream().map(Rule::getId).collect(Collectors.toSet()));
        Rule merged = updated.stream().filter(r -> Long.valueOf(201L).equals(r.getId()))
                .findFirst().orElseThrow();
        assertEquals(200L, merged.getMergedInto());
        assertEquals(false, merged.getEffective());
        assertEquals("COMPANY", merged.getTier());
        assertEquals("众冠", merged.getOwnerCompanyKey());

        Rule otherCompany = updated.stream().filter(r -> Long.valueOf(300L).equals(r.getId()))
                .findFirst().orElseThrow();
        assertNull(otherCompany.getMergedInto());
        assertEquals(true, otherCompany.getEffective());
        assertEquals("COMPANY", otherCompany.getTier());
        assertEquals("甲", otherCompany.getOwnerCompanyKey());

        assertTrue(updated.stream().noneMatch(r -> Long.valueOf(100L).equals(r.getId())));
        assertTrue(updated.stream().noneMatch(r -> Long.valueOf(200L).equals(r.getId())));

        List<RuleSource> included = insertedSources.stream()
                .filter(s -> Long.valueOf(200L).equals(s.getRuleId())).toList();
        assertEquals(1, included.size());
        assertEquals("INCLUDED", included.get(0).getSourceRole());
        assertEquals("LOOSER", included.get(0).getRelation());
        assertTrue(insertedSources.stream().noneMatch(s -> Long.valueOf(200L).equals(s.getRuleId())
                && "PRIMARY".equals(s.getSourceRole())));
    }

    @Test
    @SuppressWarnings("unchecked")
    void publicBranchSelectionDoesNotTouchCompanyRules() {
        stub();
        Map<String, Object> plan = service.preview("lease").get(0);
        String mergeKey = String.valueOf(plan.get("mergeKey"));
        Map<String, Object> branch = list(plan, "publicBranches").get(0);
        String branchKey = String.valueOf(branch.get("branchKey"));

        service.apply(new RuleMergeRequest("lease", false, List.of(
                new RuleMergeRequest.Selection("PUBLIC_BRANCH", mergeKey, branchKey, null))));

        assertEquals(Set.of(100L),
                updated.stream().map(Rule::getId).collect(Collectors.toSet()));
        Rule pub = updated.get(0);
        assertNull(pub.getMergedInto());
        assertEquals(true, pub.getEffective());
        assertEquals("PUBLIC", pub.getTier());
        assertNull(pub.getOwnerCompanyKey());
    }

    @Test
    @SuppressWarnings("unchecked")
    void equivalentMaterialNamesMergeIntoOneBranchAndMarkLoser() {
        String materialA = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"修缮责任\"}]";
        String materialB = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\",\"content\":\"修缮责任\"}]";
        Rule left = rule(1L, "D-1-30", 11L, "PUBLIC", null, materialA);
        Rule right = rule(2L, "D-3-36", 11L, "PUBLIC", null, materialB);
        left.setReviewRequired(false);
        right.setReviewRequired(false);
        when(rules.selectList(any())).thenReturn(List.of(left, right));
        when(clauses.selectById(any())).thenAnswer(inv -> clause(11L, 1L, "签订书面租赁合同"));
        when(policies.selectById(any())).thenAnswer(inv -> policy(1L, null));
        when(sources.selectList(any())).thenReturn(List.of());
        when(sources.selectCount(any())).thenReturn(0L);
        when(sources.insert(any(RuleSource.class))).thenAnswer(inv -> {
            insertedSources.add(inv.getArgument(0));
            return 1;
        });
        when(rules.updateById(any(Rule.class))).thenAnswer(inv -> {
            updated.add(inv.getArgument(0));
            return 1;
        });
        service.setContentEquivalence(new ContentEquivalence() {
            @Override
            public boolean equivalent(String material, String leftContent, String rightContent) {
                return java.util.Objects.equals(leftContent, rightContent);
            }

            @Override
            public boolean materialEquivalent(String leftMaterial, String rightMaterial) {
                return Set.of(leftMaterial, rightMaterial).equals(Set.of("书面租赁合同", "租赁合同"));
            }
        });

        List<Map<String, Object>> plans = service.preview("lease");
        assertEquals(1, plans.size());
        Map<String, Object> plan = plans.get(0);
        List<Map<String, Object>> branches = list(plan, "publicBranches");
        assertEquals(1, branches.size());
        List<Map<String, Object>> rows = list(branches.get(0), "rules");
        assertEquals(2, rows.size());
        Map<String, Object> loserRow = rows.stream()
                .filter(r -> "D-3-36".equals(r.get("code"))).findFirst().orElseThrow();
        assertEquals("D-1-30", loserRow.get("targetCode"));

        service.apply(new RuleMergeRequest("lease", false, List.of(
                new RuleMergeRequest.Selection("PUBLIC_BRANCH",
                        String.valueOf(plan.get("mergeKey")), String.valueOf(branches.get(0).get("branchKey")), null))));

        Rule loser = updated.stream().filter(r -> Long.valueOf(2L).equals(r.getId()))
                .findFirst().orElseThrow();
        assertEquals(1L, loser.getMergedInto());
        assertEquals(false, loser.getEffective());
    }
}
