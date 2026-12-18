package com.pcmvp.policy.structure.semantic;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 公共政策不受门控、企业制度按字号门控、跨条线规则被丢弃。 */
class LeaseRuleScopeTest {

    private final ClauseMapper clauses = mock(ClauseMapper.class);
    private final PolicyMapper policies = mock(PolicyMapper.class);
    private final LeaseRuleScope scope = new LeaseRuleScope(clauses, policies,
            new InstitutionScopeResolver());

    private static Rule rule(long clauseId) {
        Rule r = new Rule();
        r.setClauseId(clauseId);
        return r;
    }

    private static Clause clause(long id, long policyId) {
        Clause c = new Clause();
        c.setId(id);
        c.setPolicyId(policyId);
        return c;
    }

    private static Policy policy(long id, String ownerCompany, String key) {
        Policy p = new Policy();
        p.setId(id);
        p.setTitle("政策" + id);
        p.setOwnerCompany(ownerCompany);
        p.setOwnerCompanyKey(key);
        return p;
    }

    @SuppressWarnings("unchecked")
    private void stubClauses(Map<Long, Long> clausePolicy) {
        when(clauses.selectList(any(Wrapper.class)))
                .thenReturn(clausePolicy.entrySet().stream()
                        .map(e -> clause(e.getKey(), e.getValue())).toList());
    }

    @SuppressWarnings("unchecked")
    private void stubPolicies(List<Policy> rows) {
        when(policies.selectList(any(Wrapper.class))).thenReturn(rows);
    }

    @Test
    void publicPoliciesAreNeverGatedEvenOnLegacyEmptyFact() {
        stubClauses(Map.of(100L, 5L));
        stubPolicies(List.of(policy(5L, null, null)));
        Rule municipal = rule(100L);
        LeaseRuleScope.Decision decision = scope.apply(List.of(municipal), Map.of(), null);
        assertEquals(List.of(municipal), decision.rules());
        assertEquals(List.of(5L), decision.policyIds());
        assertTrue(decision.institutionHits().isEmpty());
        assertTrue(decision.overlayUnits().isEmpty(), "非租赁/无场景规则不启用分层叠加");
    }

    @Test
    @SuppressWarnings("unchecked")
    void leaseScenarioProducesOverlayUnits() {
        Clause clause = clause(100L, 5L);
        clause.setTitle("集体资产对外招租");
        when(clauses.selectList(any(Wrapper.class))).thenReturn(List.of(clause));
        stubPolicies(List.of(policy(5L, null, null)));
        Rule publicRule = leaseRule(100L, "COLLECTIVE");
        publicRule.setId(1L);
        publicRule.setCode("D-1-2");
        publicRule.setName("大额非公开招租");
        publicRule.setTier("PUBLIC");
        publicRule.setDsl("[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]");
        publicRule.setReviewRequired(true);

        LeaseRuleScope.Decision decision = scope.apply(List.of(publicRule), Map.of(), "COLLECTIVE");

        assertEquals(List.of(publicRule), decision.rules());
        assertEquals(1, decision.overlayUnits().size());
        assertEquals("D-1-2", decision.overlayUnits().get(0).executionRule().getCode());
        assertEquals("PUBLIC", decision.overlayUnits().get(0).tier());
    }

    @Test
    void nonLeaseScenarioKeepsRulesAndHasNoOverlayUnits() {
        stubClauses(Map.of(100L, 5L));
        stubPolicies(List.of(policy(5L, null, null)));
        Rule asset = rule(100L);
        asset.setId(9L);
        asset.setCode("A-1");
        asset.setScenario("asset");
        LeaseRuleScope.Decision decision = scope.apply(List.of(asset), Map.of(), null);
        assertEquals(List.of(asset), decision.rules());
        assertTrue(decision.overlayUnits().isEmpty());
    }

    @Test
    void unmatchedInstitutionPolicyIsExcluded() {
        stubClauses(Map.of(200L, 7L));
        stubPolicies(List.of(policy(7L, "云溪股份有限公司", "云溪")));
        LeaseRuleScope.Decision decision = scope.apply(List.of(rule(200L)),
                Map.of("party_names", List.of("青竹贸易有限公司"), "party_roles", List.of("LESSEE")), null);
        assertTrue(decision.rules().isEmpty());
        assertTrue(decision.policyIds().isEmpty());
        assertTrue(decision.institutionHits().isEmpty());
    }

    @Test
    void matchedInstitutionPolicyIsMergedWithEvidence() {
        stubClauses(Map.of(100L, 5L, 200L, 7L));
        stubPolicies(List.of(policy(5L, null, null), policy(7L, "云溪股份有限公司", "云溪")));
        Rule publicRule = rule(100L);
        Rule institutionRule = rule(200L);
        LeaseRuleScope.Decision decision = scope.apply(List.of(publicRule, institutionRule),
                Map.of("party_names", List.of("海城市云溪股份有限公司"),
                        "party_roles", List.of("LESSOR")), null);
        assertEquals(List.of(publicRule, institutionRule), decision.rules());
        assertEquals(List.of(5L, 7L), decision.policyIds());
        assertEquals(1, decision.institutionHits().size());
        assertEquals(7L, decision.institutionHits().get(0).policyId());
        assertEquals("LESSOR", decision.institutionHits().get(0).matchedPartyRole());
    }

    @Test
    void otherSegmentLeaseRuleIsDropped() {
        stubClauses(Map.of(100L, 5L));
        stubPolicies(List.of(policy(5L, null, null)));
        Rule government = leaseRule(100L, "GOVERNMENT");
        Rule collective = leaseRule(100L, "COLLECTIVE");
        Rule legacy = leaseRule(100L, null);
        LeaseRuleScope.Decision decision = scope.apply(List.of(government, collective, legacy),
                Map.of(), "COLLECTIVE");
        assertEquals(List.of(collective), decision.rules());
    }

    @Test
    void leaseRuleIsDroppedWhenSegmentMissing() {
        stubClauses(Map.of(100L, 5L));
        stubPolicies(List.of(policy(5L, null, null)));
        LeaseRuleScope.Decision decision = scope.apply(List.of(leaseRule(100L, "GOVERNMENT")), Map.of(), null);
        assertTrue(decision.rules().isEmpty(), "租赁场景缺条线时一条租赁规则都不放行");
    }

    private static Rule leaseRule(long clauseId, String segment) {
        Rule r = rule(clauseId);
        r.setScenario("lease");
        r.setLeaseSegment(segment);
        return r;
    }

    @Test
    void keepDropsRulesOfExcludedPoliciesAndKeepsUnscopedRules() {
        Rule municipal = new Rule();
        municipal.setClauseId(100L);
        Rule district = new Rule();
        district.setClauseId(200L);
        Rule loose = new Rule();
        List<Rule> kept = LeaseRuleScope.keep(List.of(municipal, district, loose),
                Map.of(100L, 16L, 200L, 17L), java.util.Set.of(16L));
        assertEquals(List.of(municipal, loose), kept);
    }
}
