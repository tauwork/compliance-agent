package com.pcmvp.policy.structure.semantic;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pcmvp.rule.domain.RulePredicate;
import com.pcmvp.rule.mapper.RulePredicateMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LeaseDocumentCutterPredicateUpdateTest {

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), RulePredicate.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void existingPredicateRowIsSyncedWithBranchesDerivedAndApplies() {
        RulePredicateMapper mapper = mock(RulePredicateMapper.class);
        RulePredicate existing = new RulePredicate();
        existing.setId(9L);
        existing.setCode("SINGLE_SOURCE_LAWFUL");
        existing.setName("旧名");
        existing.setBranches("[{\"branch\":\"OLD\",\"dsl\":[]}]");
        existing.setDerivedField(null);
        when(mapper.selectOne(any())).thenReturn(existing);

        LeaseDocumentCutter cutter = new LeaseDocumentCutter(
                null, null, null, null, mapper,
                new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
                null, null, null, null, null);

        RuleCandidate candidate = new RuleCandidate("n", "n#1", RuleCandidate.PREDICATE,
                "SINGLE_SOURCE_LAWFUL", "SINGLE_SOURCE_LAWFUL", null, null, null, "SINGLE_SOURCE_LAWFUL");
        SemanticResult semantic = new SemanticResult(List.of(), List.of(), List.of(candidate), List.of());

        cutter.writePredicates(16L, semantic);

        org.mockito.ArgumentCaptor<Wrapper<RulePredicate>> captor =
                org.mockito.ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String setSql = ((LambdaUpdateWrapper<RulePredicate>) captor.getValue()).getSqlSet();
        assertNotNull(setSql);
        assertTrue(setSql.contains("branches"));
        assertTrue(setSql.contains("derived_field"));
        assertTrue(setSql.contains("applies_field"));
        assertTrue(setSql.contains("applies_value"));
        assertTrue(setSql.contains("enabled"));
    }
}
