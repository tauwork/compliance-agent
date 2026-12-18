package com.pcmvp.rule.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleCategory;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.ClauseItemExcerptMapper;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.model.SegmentException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 规则条线约束：租赁规则缺条线 400、规则与规则集条线不一致 400（含未归集）、归集只认同条线规则集。 */
class RulePlacementTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        TableInfoHelper.initTableInfo(assistant, Rule.class);
        TableInfoHelper.initTableInfo(assistant, RuleSet.class);
        TableInfoHelper.initTableInfo(assistant, RuleCategory.class);
        TableInfoHelper.initTableInfo(assistant, RuleSource.class);
    }

    private final RuleMapper mapper = mock(RuleMapper.class);
    private final RuleCategoryMapper categoryMapper = mock(RuleCategoryMapper.class);
    private final RuleSetMapper setMapper = mock(RuleSetMapper.class);
    private final RuleSourceMapper sourceMapper = mock(RuleSourceMapper.class);
    private final ClauseItemExcerptMapper clauseItemExcerpts = mock(ClauseItemExcerptMapper.class);
    private final DroolsEvalService evalService = mock(DroolsEvalService.class);
    private final RuleService service =
            new RuleService(mapper, categoryMapper, setMapper, sourceMapper, clauseItemExcerpts, evalService);

    private static RuleSet set(long id, String groupCode, String segment) {
        RuleSet set = new RuleSet();
        set.setId(id);
        set.setGroupCode(groupCode);
        set.setLeaseSegment(segment);
        set.setScenario(segment == null ? null : "lease");
        return set;
    }

    private static Rule leaseRule(String segment) {
        Rule rule = new Rule();
        rule.setScenario("lease");
        rule.setLeaseSegment(segment);
        rule.setReviewRequired(false);
        return rule;
    }

    @Test
    void leaseRuleWithoutSegmentRejected() {
        SegmentException e = assertThrows(SegmentException.class, () -> service.create(leaseRule(null)));
        assertEquals("LEASE_SEGMENT_REQUIRED", e.code());
    }

    @Test
    void createInheritsSegmentFromSet() {
        when(setMapper.selectById(5L)).thenReturn(set(5L, "LEASE", "GOVERNMENT"));
        Rule rule = leaseRule(null);
        rule.setSetId(5L);

        service.create(rule);

        assertEquals("GOVERNMENT", rule.getLeaseSegment());
    }

    @Test
    void createRejectsSegmentMismatch() {
        when(setMapper.selectById(5L)).thenReturn(set(5L, "LEASE", "GOVERNMENT"));
        Rule rule = leaseRule("COLLECTIVE");
        rule.setSetId(5L);

        SegmentException e = assertThrows(SegmentException.class, () -> service.create(rule));
        assertEquals("RULE_SEGMENT_MISMATCH", e.code());
    }

    @Test
    void createIntoUncollectedRejected() {
        when(setMapper.selectById(4L)).thenReturn(set(4L, "OTHER", null));
        Rule rule = leaseRule("GOVERNMENT");
        rule.setSetId(4L);

        SegmentException e = assertThrows(SegmentException.class, () -> service.create(rule));
        assertEquals("RULE_SEGMENT_MISMATCH", e.code(), "未归集不是租赁规则的暂存区");
    }

    @Test
    void assignRejectsCrossSegment() {
        when(setMapper.selectById(5L)).thenReturn(set(5L, "LEASE", "GOVERNMENT"));
        Rule rule = leaseRule("COLLECTIVE");
        rule.setId(1L);
        when(mapper.selectById(1L)).thenReturn(rule);

        SegmentException e = assertThrows(SegmentException.class, () -> service.assign(1L, 5L));
        assertEquals("RULE_SEGMENT_MISMATCH", e.code());
    }

    @Test
    void assignToUncollectedRejected() {
        when(setMapper.selectById(4L)).thenReturn(set(4L, "OTHER", null));
        Rule rule = leaseRule("GOVERNMENT");
        rule.setId(1L);
        when(mapper.selectById(1L)).thenReturn(rule);

        SegmentException e = assertThrows(SegmentException.class, () -> service.assign(1L, 4L));
        assertEquals("RULE_SEGMENT_MISMATCH", e.code());
    }

    @Test
    void placeUsesSameSegmentSet() {
        when(setMapper.selectOne(any())).thenReturn(set(5L, "LEASE", "GOVERNMENT"));
        Rule rule = leaseRule("GOVERNMENT");

        service.place(rule, "GOVERNMENT");

        assertEquals(5L, rule.getSetId());
    }

    @Test
    void placeRejectsWhenNoSameSegmentSet() {
        when(setMapper.selectOne(any())).thenReturn(null);
        Rule rule = leaseRule("GOVERNMENT");

        SegmentException e = assertThrows(SegmentException.class, () -> service.place(rule, "GOVERNMENT"));
        assertEquals("LEASE_SEGMENT_REQUIRED", e.code(), "找不到同条线规则集时直接拒绝，不回落未归集");
    }

    @Test
    void placeRejectsLeaseRuleWithoutSegment() {
        SegmentException e = assertThrows(SegmentException.class, () -> service.place(leaseRule(null), null));
        assertEquals("LEASE_SEGMENT_REQUIRED", e.code());
    }

    @Test
    void placeKeepsSetIdWhenAlreadyAssigned() {
        Rule rule = leaseRule("GOVERNMENT");
        rule.setSetId(5L);

        service.place(rule, "GOVERNMENT");

        assertEquals(5L, rule.getSetId());
        verify(setMapper, never()).selectOne(any());
    }
}
