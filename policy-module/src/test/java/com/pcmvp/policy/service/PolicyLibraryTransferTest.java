package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pcmvp.policy.audit.PolicyAudit;
import com.pcmvp.policy.dedup.PolicyDedupService;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyCategory;
import com.pcmvp.policy.domain.PolicyLibrary;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.ObligationMapper;
import com.pcmvp.policy.mapper.PolicyCategoryMapper;
import com.pcmvp.policy.mapper.PolicyLibraryMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleCategory;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PolicyLibraryTransferTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        TableInfoHelper.initTableInfo(assistant, Policy.class);
        TableInfoHelper.initTableInfo(assistant, Clause.class);
        TableInfoHelper.initTableInfo(assistant, PolicyCategory.class);
        TableInfoHelper.initTableInfo(assistant, PolicyLibrary.class);
        TableInfoHelper.initTableInfo(assistant, Rule.class);
        TableInfoHelper.initTableInfo(assistant, RuleCategory.class);
        TableInfoHelper.initTableInfo(assistant, RuleSet.class);
        TableInfoHelper.initTableInfo(assistant, com.pcmvp.rule.domain.RuleReview.class);
    }

    @Test
    void movesPolicyAndItsRulesToTargetLibraryRuleSet() {
        PolicyMapper policyMapper = mock(PolicyMapper.class);
        ClauseMapper clauseMapper = mock(ClauseMapper.class);
        ObligationMapper obligationMapper = mock(ObligationMapper.class);
        RuleMapper ruleMapper = mock(RuleMapper.class);
        com.pcmvp.rule.mapper.RuleSourceMapper ruleSourceMapper =
                mock(com.pcmvp.rule.mapper.RuleSourceMapper.class);
        RuleSetMapper ruleSetMapper = mock(RuleSetMapper.class);
        RuleCategoryMapper ruleCategoryMapper = mock(RuleCategoryMapper.class);
        PolicyCategoryMapper categoryMapper = mock(PolicyCategoryMapper.class);
        PolicyLibraryMapper libraryMapper = mock(PolicyLibraryMapper.class);
        PolicyDocService docService = mock(PolicyDocService.class);
        PolicyDedupService dedupService = mock(PolicyDedupService.class);
        com.pcmvp.policy.classify.PolicyScenarioDetector scenarioDetector =
                mock(com.pcmvp.policy.classify.PolicyScenarioDetector.class);
        com.pcmvp.policy.classify.LeaseSegmentDetector segmentDetector =
                mock(com.pcmvp.policy.classify.LeaseSegmentDetector.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PolicyAudit> audit = mock(ObjectProvider.class);

        PolicyService service = new PolicyService(policyMapper, clauseMapper, obligationMapper, ruleMapper,
                ruleSourceMapper, ruleSetMapper, ruleCategoryMapper, categoryMapper, libraryMapper,
                docService, dedupService, scenarioDetector, segmentDetector, audit);

        Policy policy = new Policy();
        policy.setId(7L);
        policy.setLibraryId(1L);
        policy.setLeaseSegment("COLLECTIVE");
        when(policyMapper.selectById(7L)).thenReturn(policy);

        PolicyCategory category = new PolicyCategory();
        category.setId(1L);
        category.setName("三资监管");
        when(categoryMapper.selectById(1L)).thenReturn(category);

        PolicyLibrary target = new PolicyLibrary();
        target.setId(3L);
        target.setCategoryId(1L);
        target.setName("政府物业租赁");
        target.setGroupCode("LEASE");
        target.setLeaseSegment("GOVERNMENT");
        when(libraryMapper.selectById(3L)).thenReturn(target);

        RuleCategory ruleCategory = new RuleCategory();
        ruleCategory.setId(1L);
        ruleCategory.setName("三资监管");
        when(ruleCategoryMapper.selectOne(any())).thenReturn(ruleCategory);

        RuleSet targetSet = new RuleSet();
        targetSet.setId(3L);
        targetSet.setName("政府物业租赁");
        targetSet.setScenario("lease");
        targetSet.setGroupCode("LEASE");
        targetSet.setLeaseSegment("GOVERNMENT");
        when(ruleSetMapper.selectOne(any())).thenReturn(targetSet);

        Clause clause = new Clause();
        clause.setId(10L);
        when(clauseMapper.selectList(any())).thenReturn(List.of(clause));

        Rule rule = new Rule();
        rule.setId(20L);
        rule.setCode("D-7-1");
        rule.setSetId(1L);
        rule.setScenario("asset");
        rule.setLeaseSegment("COLLECTIVE");
        when(ruleMapper.selectList(any())).thenReturn(List.of(rule));

        Map<String, Object> result = service.changeLibrary(7L, 3L);

        assertEquals(3L, result.get("ruleSetId"));
        assertEquals("政府物业租赁", result.get("ruleSetName"));
        assertEquals("lease", result.get("scenario"));
        assertEquals(1, result.get("movedRules"));
        assertEquals(3L, rule.getSetId());
        assertEquals("lease", rule.getScenario());
        // 政策跨条线迁移后，规则条线一起改
        assertEquals("GOVERNMENT", rule.getLeaseSegment());
        assertEquals("COLLECTIVE", result.get("fromSegment"));
        assertEquals("GOVERNMENT", result.get("toSegment"));
        verify(ruleMapper).updateById(rule);
        verify(policyMapper).update(any(), any(Wrapper.class));
    }
}
