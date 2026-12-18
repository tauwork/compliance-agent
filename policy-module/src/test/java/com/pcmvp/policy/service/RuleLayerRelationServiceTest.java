package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.overlay.RuleOverlayPlanner;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 治理侧公共基线对照：与判定规划器同源。 */
class RuleLayerRelationServiceTest {

    private static final String AREA_3000 =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String AREA_5000 =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
    private static final String ANNUAL_300 =
            "[{\"field\":\"annual_rent\",\"op\":\"gt\",\"value\":300},"
                    + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";

    private final RuleMapper rules = mock(RuleMapper.class);
    private final ClauseMapper clauses = mock(ClauseMapper.class);
    private final PolicyMapper policies = mock(PolicyMapper.class);
    private final RuleLayerRelationService service = new RuleLayerRelationService(
            rules, clauses, policies, new RuleOverlayPlanner());

    private static Rule rule(long id, String code, long clauseId, String tier, String owner, String dsl) {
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

    private static Clause clause(long id, long policyId) {
        Clause c = new Clause();
        c.setId(id);
        c.setPolicyId(policyId);
        c.setTitle("集体资产对外招租");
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

    @SuppressWarnings("unchecked")
    private void stub(Rule company, Rule publicRule) {
        when(rules.selectById(company.getId())).thenReturn(company);
        when(rules.selectList(any(Wrapper.class))).thenReturn(List.of(company, publicRule));
        when(clauses.selectList(any(Wrapper.class)))
                .thenReturn(List.of(clause(11L, 1L), clause(51L, 5L)));
        when(policies.selectList(any(Wrapper.class)))
                .thenReturn(List.of(policy(1L, null), policy(5L, "众冠")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void companyWiderThanBaselineIsAnnotated() {
        Rule company = rule(200L, "D-5-20", 51L, "COMPANY", "众冠", AREA_5000);
        Rule base = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_3000);
        stub(company, base);

        Map<String, Object> out = service.relationOf(200L);

        assertEquals(200L, out.get("ruleId"));
        assertEquals("COMPANY", out.get("tier"));
        assertEquals("众冠", out.get("ownerCompanyKey"));
        @SuppressWarnings("unchecked")
        Map<String, Object> baseline = (Map<String, Object>) out.get("baseline");
        assertEquals("D-1-2", baseline.get("code"));
        assertEquals("LOOSER", baseline.get("relation"));
        assertEquals("WIDER_THAN_PUBLIC_BASELINE", out.get("anomaly"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void companyStricterShowsBaselineWithoutAnomaly() {
        Rule company = rule(200L, "D-5-11", 51L, "COMPANY", "众冠", AREA_3000);
        Rule base = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_5000);
        stub(company, base);

        Map<String, Object> out = service.relationOf(200L);

        Map<String, Object> baseline = (Map<String, Object>) out.get("baseline");
        assertEquals("D-1-2", baseline.get("code"));
        assertEquals("STRICTER", baseline.get("relation"));
        assertNull(out.get("anomaly"));
    }

    @Test
    void companyWithoutBaselineReturnsNullBaseline() {
        Rule company = rule(200L, "D-5-12", 51L, "COMPANY", "众冠", ANNUAL_300);
        Rule base = rule(100L, "D-1-2", 11L, "PUBLIC", null, AREA_5000);
        stub(company, base);

        Map<String, Object> out = service.relationOf(200L);

        assertEquals("COMPANY", out.get("tier"));
        assertNull(out.get("baseline"));
        assertNull(out.get("anomaly"));
    }
}
