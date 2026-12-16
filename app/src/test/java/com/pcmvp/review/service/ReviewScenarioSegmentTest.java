package com.pcmvp.review.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pcmvp.ontology.domain.OntologyCategory;
import com.pcmvp.ontology.domain.OntologyLibrary;
import com.pcmvp.ontology.mapper.OntologyCategoryMapper;
import com.pcmvp.ontology.mapper.OntologyLibraryMapper;
import com.pcmvp.policy.domain.PolicyCategory;
import com.pcmvp.policy.domain.PolicyLibrary;
import com.pcmvp.policy.mapper.PolicyCategoryMapper;
import com.pcmvp.policy.mapper.PolicyLibraryMapper;
import com.pcmvp.review.domain.DocumentCategory;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.domain.ReviewScenario;
import com.pcmvp.review.domain.ReviewScenarioDocumentLibrary;
import com.pcmvp.review.domain.ReviewScenarioLibrary;
import com.pcmvp.review.domain.ReviewScenarioOntology;
import com.pcmvp.review.domain.ReviewScenarioRuleSet;
import com.pcmvp.review.mapper.DocumentCategoryMapper;
import com.pcmvp.review.mapper.DocumentLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioDocumentLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioMapper;
import com.pcmvp.review.mapper.ReviewScenarioOntologyMapper;
import com.pcmvp.review.mapper.ReviewScenarioRuleSetMapper;
import com.pcmvp.rule.domain.RuleCategory;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import com.pcmvp.rule.model.SegmentException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 审核场景条线约束：四类链接跨条线一律 400，租赁场景必须带条线，匹配场景时只取同条线。 */
class ReviewScenarioSegmentTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        TableInfoHelper.initTableInfo(assistant, ReviewScenario.class);
        TableInfoHelper.initTableInfo(assistant, ReviewScenarioLibrary.class);
        TableInfoHelper.initTableInfo(assistant, ReviewScenarioDocumentLibrary.class);
        TableInfoHelper.initTableInfo(assistant, ReviewScenarioRuleSet.class);
        TableInfoHelper.initTableInfo(assistant, ReviewScenarioOntology.class);
        TableInfoHelper.initTableInfo(assistant, DocumentCategory.class);
        TableInfoHelper.initTableInfo(assistant, DocumentLibrary.class);
        TableInfoHelper.initTableInfo(assistant, PolicyCategory.class);
        TableInfoHelper.initTableInfo(assistant, PolicyLibrary.class);
        TableInfoHelper.initTableInfo(assistant, RuleCategory.class);
        TableInfoHelper.initTableInfo(assistant, RuleSet.class);
        TableInfoHelper.initTableInfo(assistant, OntologyCategory.class);
        TableInfoHelper.initTableInfo(assistant, OntologyLibrary.class);
    }

    private final ReviewScenarioMapper scenarios = mock(ReviewScenarioMapper.class);
    private final ReviewScenarioLibraryMapper scenarioLibraries = mock(ReviewScenarioLibraryMapper.class);
    private final ReviewScenarioDocumentLibraryMapper scenarioDocuments = mock(ReviewScenarioDocumentLibraryMapper.class);
    private final ReviewScenarioRuleSetMapper scenarioRuleSets = mock(ReviewScenarioRuleSetMapper.class);
    private final ReviewScenarioOntologyMapper scenarioOntologies = mock(ReviewScenarioOntologyMapper.class);
    private final DocumentCategoryMapper documentCategories = mock(DocumentCategoryMapper.class);
    private final DocumentLibraryMapper documentLibraries = mock(DocumentLibraryMapper.class);
    private final PolicyCategoryMapper policyCategories = mock(PolicyCategoryMapper.class);
    private final PolicyLibraryMapper policyLibraries = mock(PolicyLibraryMapper.class);
    private final RuleCategoryMapper ruleCategories = mock(RuleCategoryMapper.class);
    private final RuleSetMapper ruleSets = mock(RuleSetMapper.class);
    private final OntologyCategoryMapper ontologyCategories = mock(OntologyCategoryMapper.class);
    private final OntologyLibraryMapper ontologyLibraries = mock(OntologyLibraryMapper.class);

    private final ReviewScenarioService service = new ReviewScenarioService(scenarios, scenarioLibraries,
            scenarioDocuments, scenarioRuleSets, scenarioOntologies, documentCategories, documentLibraries,
            policyCategories, policyLibraries, ruleCategories, ruleSets, ontologyCategories, ontologyLibraries);

    /** 模拟自增主键回填：replaceLinks / view 都依赖 insert 后的 id。 */
    private void stubInsert() {
        org.mockito.Mockito.doAnswer(invocation -> {
            ReviewScenario row = invocation.getArgument(0);
            row.setId(9L);
            when(scenarios.selectById(9L)).thenReturn(row);
            return 1;
        }).when(scenarios).insert(any(ReviewScenario.class));
    }

    @Test
    void crossSegmentRuleSetRejected() {
        stubInsert();
        when(documentLibraries.selectById(1L)).thenReturn(documentLibrary(1L, "政府物业租赁", "lease", "GOVERNMENT"));
        when(ruleSets.selectById(3L)).thenReturn(ruleSet(3L, "集体物业租赁", "COLLECTIVE"));

        SegmentException e = assertThrows(SegmentException.class, () -> service.create("政府物业租赁审核", null,
                List.of(1L), List.of(), List.of(3L), List.of(), "GOVERNMENT"));
        assertEquals("SEGMENT_LINK_MISMATCH", e.code());
    }

    @Test
    void crossSegmentKnowledgeLibraryRejected() {
        stubInsert();
        when(documentLibraries.selectById(1L)).thenReturn(documentLibrary(1L, "政府物业租赁", "lease", "GOVERNMENT"));
        when(policyLibraries.selectById(3L)).thenReturn(policyLibrary(3L, "集体物业租赁", "COLLECTIVE"));

        SegmentException e = assertThrows(SegmentException.class, () -> service.create("政府物业租赁审核", null,
                List.of(1L), List.of(3L), List.of(), List.of(), "GOVERNMENT"));
        assertEquals("SEGMENT_LINK_MISMATCH", e.code());
    }

    @Test
    void crossSegmentDocumentLibraryRejected() {
        stubInsert();
        when(documentLibraries.selectById(2L)).thenReturn(documentLibrary(2L, "集体物业租赁", "lease", "COLLECTIVE"));

        SegmentException e = assertThrows(SegmentException.class, () -> service.create("政府物业租赁审核", null,
                List.of(2L), List.of(), List.of(), List.of(), "GOVERNMENT"));
        assertEquals("SEGMENT_LINK_MISMATCH", e.code());
    }

    @Test
    void crossSegmentOntologyLibraryRejected() {
        stubInsert();
        when(documentLibraries.selectById(1L)).thenReturn(documentLibrary(1L, "政府物业租赁", "lease", "GOVERNMENT"));
        when(ontologyLibraries.selectById(7L)).thenReturn(ontologyLibrary(7L, "集体物业租赁", "lease", "COLLECTIVE"));

        SegmentException e = assertThrows(SegmentException.class, () -> service.create("政府物业租赁审核", null,
                List.of(1L), List.of(), List.of(), List.of(7L), "GOVERNMENT"));
        assertEquals("SEGMENT_LINK_MISMATCH", e.code());
    }

    @Test
    void leaseScenarioWithoutSegmentRejected() {
        stubInsert();
        when(documentLibraries.selectById(1L)).thenReturn(documentLibrary(1L, "政府物业租赁", "lease", "GOVERNMENT"));

        SegmentException e = assertThrows(SegmentException.class, () -> service.create("政府物业租赁审核", null,
                List.of(1L), List.of(), List.of(), List.of(), null));
        assertEquals("LEASE_SEGMENT_REQUIRED", e.code());
    }

    @Test
    void nonLeaseScenarioWithSegmentRejected() {
        stubInsert();
        when(documentLibraries.selectById(4L)).thenReturn(documentLibrary(4L, "资产处置", "asset", null));

        SegmentException e = assertThrows(SegmentException.class, () -> service.create("资产处置审核", null,
                List.of(4L), List.of(), List.of(), List.of(), "GOVERNMENT"));
        assertEquals("SEGMENT_LINK_MISMATCH", e.code());
    }

    @Test
    void sameSegmentLinksAccepted() {
        stubInsert();
        when(documentLibraries.selectById(1L)).thenReturn(documentLibrary(1L, "政府物业租赁", "lease", "GOVERNMENT"));
        when(ruleSets.selectById(5L)).thenReturn(ruleSet(5L, "政府物业租赁", "GOVERNMENT"));

        Map<String, Object> view = service.create("政府物业租赁审核", null,
                List.of(1L), List.of(), List.of(5L), List.of(), "GOVERNMENT");

        assertEquals("GOVERNMENT", view.get("leaseSegment"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void matchingOnlyReturnsSameSegmentScenarios() {
        ReviewScenario government = scenario(1L, "政府物业租赁审核", "GOVERNMENT");
        ReviewScenario collective = scenario(2L, "集体物业租赁审核", "COLLECTIVE");
        when(scenarios.selectList(any(Wrapper.class))).thenReturn(List.of(government, collective));
        when(scenarioDocuments.selectList(any(Wrapper.class))).thenReturn(List.of(documentLink(1L, 1L), documentLink(2L, 1L)));

        List<Map<String, Object>> matched = service.matching(1L, "COLLECTIVE");

        assertEquals(1, matched.size());
        assertEquals("集体物业租赁审核", matched.get(0).get("name"));
    }

    private static ReviewScenario scenario(long id, String name, String segment) {
        ReviewScenario row = new ReviewScenario();
        row.setId(id);
        row.setName(name);
        row.setLeaseSegment(segment);
        return row;
    }

    private static ReviewScenarioDocumentLibrary documentLink(long scenarioId, long libraryId) {
        ReviewScenarioDocumentLibrary link = new ReviewScenarioDocumentLibrary();
        link.setScenarioId(scenarioId);
        link.setLibraryId(libraryId);
        return link;
    }

    private static DocumentLibrary documentLibrary(long id, String name, String scenario, String segment) {
        DocumentLibrary lib = new DocumentLibrary();
        lib.setId(id);
        lib.setName(name);
        lib.setScenario(scenario);
        lib.setLeaseSegment(segment);
        return lib;
    }

    private static OntologyLibrary ontologyLibrary(long id, String name, String scenario, String segment) {
        OntologyLibrary lib = new OntologyLibrary();
        lib.setId(id);
        lib.setName(name);
        lib.setScenario(scenario);
        lib.setLeaseSegment(segment);
        return lib;
    }

    private static RuleSet ruleSet(long id, String name, String segment) {
        RuleSet set = new RuleSet();
        set.setId(id);
        set.setName(name);
        set.setGroupCode("LEASE");
        set.setLeaseSegment(segment);
        return set;
    }

    private static PolicyLibrary policyLibrary(long id, String name, String segment) {
        PolicyLibrary lib = new PolicyLibrary();
        lib.setId(id);
        lib.setName(name);
        lib.setGroupCode("LEASE");
        lib.setLeaseSegment(segment);
        return lib;
    }
}
