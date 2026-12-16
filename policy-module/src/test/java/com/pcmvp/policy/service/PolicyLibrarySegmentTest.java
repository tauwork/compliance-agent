package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pcmvp.policy.audit.PolicyAudit;
import com.pcmvp.policy.classify.LeaseSegmentDetector;
import com.pcmvp.policy.classify.PolicyScenarioDetector;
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
import com.pcmvp.rule.domain.RuleReview;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import com.pcmvp.rule.model.SegmentException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 子库条线约束：租赁子库缺条线 400、非租赁子库带条线 400、建租赁子库同步建同名规则集。 */
class PolicyLibrarySegmentTest {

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
        TableInfoHelper.initTableInfo(assistant, RuleReview.class);
    }

    private final PolicyMapper policyMapper = mock(PolicyMapper.class);
    private final ClauseMapper clauseMapper = mock(ClauseMapper.class);
    private final ObligationMapper obligationMapper = mock(ObligationMapper.class);
    private final RuleMapper ruleMapper = mock(RuleMapper.class);
    private final com.pcmvp.rule.mapper.RuleSourceMapper ruleSourceMapper =
            mock(com.pcmvp.rule.mapper.RuleSourceMapper.class);
    private final RuleSetMapper ruleSetMapper = mock(RuleSetMapper.class);
    private final RuleCategoryMapper ruleCategoryMapper = mock(RuleCategoryMapper.class);
    private final PolicyCategoryMapper categoryMapper = mock(PolicyCategoryMapper.class);
    private final PolicyLibraryMapper libraryMapper = mock(PolicyLibraryMapper.class);
    private final PolicyDocService docService = mock(PolicyDocService.class);
    private final PolicyDedupService dedupService = mock(PolicyDedupService.class);
    private final PolicyScenarioDetector scenarioDetector = mock(PolicyScenarioDetector.class);
    private final LeaseSegmentDetector segmentDetector = mock(LeaseSegmentDetector.class);

    @SuppressWarnings("unchecked")
    private final ObjectProvider<PolicyAudit> audit = mock(ObjectProvider.class);

    private PolicyService service() {
        return new PolicyService(policyMapper, clauseMapper, obligationMapper, ruleMapper,
                ruleSourceMapper, ruleSetMapper, ruleCategoryMapper, categoryMapper, libraryMapper,
                docService, dedupService, scenarioDetector, segmentDetector, audit);
    }

    private void stubCategory() {
        PolicyCategory category = new PolicyCategory();
        category.setId(1L);
        category.setName("三资监管");
        when(categoryMapper.selectById(1L)).thenReturn(category);
        RuleCategory ruleCategory = new RuleCategory();
        ruleCategory.setId(1L);
        ruleCategory.setName("三资监管");
        when(ruleCategoryMapper.selectOne(any())).thenReturn(ruleCategory);
    }

    @Test
    void leaseLibraryWithoutSegmentRejected() {
        stubCategory();
        SegmentException e = assertThrows(SegmentException.class,
                () -> service().createLibrary(1L, "政府物业租赁", null, "LEASE", null));
        assertEquals("LEASE_SEGMENT_REQUIRED", e.code());
    }

    @Test
    void nonLeaseLibraryWithSegmentRejected() {
        stubCategory();
        assertThrows(ResponseStatusException.class,
                () -> service().createLibrary(1L, "资产处置", null, "ASSET", "GOVERNMENT"));
    }

    @Test
    void leaseLibraryCreatesSameSegmentRuleSet() {
        stubCategory();
        when(ruleSetMapper.selectCount(any())).thenReturn(0L);

        PolicyLibrary lib = service().createLibrary(1L, "政府物业租赁", "政府物业租赁政策", "LEASE", "GOVERNMENT");

        assertEquals("LEASE", lib.getGroupCode());
        assertEquals("GOVERNMENT", lib.getLeaseSegment());
        assertEquals("lease", lib.getScenario());
        verify(libraryMapper).insert(lib);
        verify(ruleSetMapper).insert(any(RuleSet.class));
    }

    @Test
    void draftInheritsSegmentFromLibrary() {
        PolicyLibrary lib = new PolicyLibrary();
        lib.setId(6L);
        lib.setGroupCode("LEASE");
        lib.setLeaseSegment("GOVERNMENT");
        when(libraryMapper.selectById(6L)).thenReturn(lib);

        Policy p = new Policy();
        p.setLibraryId(6L);
        p.setLeaseSegment("COLLECTIVE");
        service().insertDraft(p);

        assertEquals("GOVERNMENT", p.getLeaseSegment(), "条线以子库为准");
        verify(policyMapper).insert(p);
    }

    @Test
    void draftIntoLeaseLibraryWithoutSegmentRejected() {
        PolicyLibrary lib = new PolicyLibrary();
        lib.setId(6L);
        lib.setGroupCode("LEASE");
        when(libraryMapper.selectById(6L)).thenReturn(lib);

        Policy p = new Policy();
        p.setLibraryId(6L);
        SegmentException e = assertThrows(SegmentException.class, () -> service().insertDraft(p));
        assertEquals("LEASE_SEGMENT_REQUIRED", e.code());
    }
}
