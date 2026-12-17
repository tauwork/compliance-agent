package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.service.RuleReviewService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 拆解准入门控的条线隔离：另一条线的已发布规则不参与比对，待办指纹带条线。 */
class RuleAdmissionSegmentTest {

    private static final String DSL = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60}]";

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        TableInfoHelper.initTableInfo(assistant, Rule.class);
        TableInfoHelper.initTableInfo(assistant, Clause.class);
        TableInfoHelper.initTableInfo(assistant, Policy.class);
    }

    private final RuleMapper rules = mock(RuleMapper.class);
    private final ClauseMapper clauses = mock(ClauseMapper.class);
    private final RuleReviewService reviews = mock(RuleReviewService.class);
    private final PolicyMapper policies = mock(PolicyMapper.class);
    private final RuleSourceMapper sources = mock(RuleSourceMapper.class);
    private final RuleDecomposeGate gate = new RuleDecomposeGate(rules, clauses, reviews, policies, sources);

    @SuppressWarnings("unchecked")
    private void stub(Rule collective, Rule government) {
        when(rules.selectList(any(Wrapper.class))).thenReturn(List.of(collective, government));
        when(clauses.selectList(any(Wrapper.class)))
                .thenReturn(List.of(clause(10L, 16L), clause(20L, 16L), clause(30L, 16L)));
        when(policies.selectList(any(Wrapper.class))).thenReturn(List.of(policy(16L)));
        when(reviews.resolvedFingerprints()).thenReturn(Set.of());
        when(sources.selectList(any(Wrapper.class))).thenReturn(List.of());
    }

    @Test
    void otherSegmentPublishedRuleIsIgnored() {
        // 集体条线同条款项发布过不同标准：若参与比对会按同一 itemId 报 update
        Rule collective = published(1L, 10L, "COLLECTIVE", 300L);
        collective.setDsl("[{\"field\":\"deposit_amount\",\"op\":\"gt\",\"value\":3}]");
        Rule government = published(2L, 20L, "GOVERNMENT", 200L);
        stub(collective, government);

        Rule incoming = draft(30L, 300L);
        RuleAdmission.Result result = gate.classify(16L, "GOVERNMENT", List.of(incoming));

        assertEquals(1, result.toInsert().size(), "同条线同标准落草稿进待合并");
        assertEquals(1, result.decisions().size());
        assertEquals("new_rule", result.decisions().get(0).type(), "另一条线的同 itemId 规则不能判成 update");
        verify(reviews).resolvedFingerprints();
    }

    @Test
    void existingSourceSkipsSilently() {
        Rule government = published(2L, 20L, "GOVERNMENT", 200L);
        stub(government, government);
        RuleSource source = new RuleSource();
        source.setRuleId(2L);
        source.setPolicyId(16L);
        source.setClauseId(30L);
        when(sources.selectList(any(Wrapper.class))).thenReturn(List.of(source));

        RuleAdmission.Result result = gate.classify(16L, "GOVERNMENT", List.of(draft(30L, 300L)));

        assertTrue(result.toInsert().isEmpty(), "该(政策, 条款)已是规则来源，静默跳过");
        assertTrue(result.decisions().isEmpty());
    }

    @Test
    void fingerprintCarriesSegment() {
        Rule government = published(2L, 20L, "GOVERNMENT", 200L);
        government.setDsl("[{\"field\":\"deposit_amount\",\"op\":\"gt\",\"value\":3}]");
        stub(government, government);

        RuleAdmission.Result gov = gate.classify(16L, "GOVERNMENT", List.of(draft(30L, 300L)));
        RuleAdmission.Result col = gate.classify(16L, "COLLECTIVE", List.of(draft(30L, 300L)));

        assertEquals("new_rule", gov.decisions().get(0).type());
        assertEquals("new_rule", col.decisions().get(0).type());
        assertNotEquals(gov.decisions().get(0).fingerprint(), col.decisions().get(0).fingerprint(),
                "同一条款项的待办在两条线上指纹不同，互不压制");
    }

    @Test
    void otherSegmentPublishedRuleIsNotAConflict() {
        // 集体条线已发布同 canon、不同级别：不过滤就会和本条线草稿判冲突
        Rule collective = published(1L, 10L, "COLLECTIVE", 100L);
        collective.setReviewRequired(true);
        Rule government = published(2L, 20L, "GOVERNMENT", 200L);
        government.setDsl("[{\"field\":\"deposit_amount\",\"op\":\"gt\",\"value\":3}]");
        stub(collective, government);

        Rule incoming = draft(30L, 300L);
        RuleAdmission.Result result = gate.classify(16L, "GOVERNMENT", List.of(incoming));

        assertEquals(1, result.toInsert().size());
        assertTrue(result.decisions().stream().noneMatch(d -> "conflict".equals(d.type())),
                "集体条线的不同级别规则不能和本条线草稿判冲突");
    }

    private static Rule published(Long id, Long clauseId, String segment, Long itemId) {
        Rule rule = new Rule();
        rule.setId(id);
        rule.setClauseId(clauseId);
        rule.setStatus("published");
        rule.setEnabled(true);
        rule.setReviewRequired(false);
        rule.setScenario("lease");
        rule.setLeaseSegment(segment);
        rule.setDsl(DSL);
        rule.setName("规则" + id);
        rule.setItemId(itemId);
        return rule;
    }

    private static Rule draft(Long clauseId, Long itemId) {
        Rule rule = new Rule();
        rule.setClauseId(clauseId);
        rule.setStatus("draft");
        rule.setEnabled(true);
        rule.setReviewRequired(false);
        rule.setScenario("lease");
        rule.setLeaseSegment("GOVERNMENT");
        rule.setDsl(DSL);
        rule.setName("新规则");
        rule.setItemId(itemId);
        return rule;
    }

    private static Clause clause(long id, long policyId) {
        Clause clause = new Clause();
        clause.setId(id);
        clause.setPolicyId(policyId);
        return clause;
    }

    private static Policy policy(long id) {
        Policy policy = new Policy();
        policy.setId(id);
        policy.setTitle("政策" + id);
        return policy;
    }
}
