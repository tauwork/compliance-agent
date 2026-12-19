package com.pcmvp.review.service;

import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.DecisionViewAssembler;
import com.pcmvp.audit.review.PredicateDerivedEvaluator;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.BizDocumentFile;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.mapper.BizDocumentMapper;
import com.pcmvp.review.mapper.ReviewRecordMapper;
import com.pcmvp.rule.service.DroolsEvalService;
import com.pcmvp.rule.service.EntryGateService;
import com.pcmvp.rule.service.MaterialChecklistService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 单据审核入口门禁：续租缺槽位 → 400 语义异常，不调用场景匹配/附件抽取/写审核记录。 */
class DocumentAuditEntryGateTest {

    private final BizDocumentMapper documents = mock(BizDocumentMapper.class);
    private final ReviewRecordMapper records = mock(ReviewRecordMapper.class);
    private final ReviewScenarioService scenarios = mock(ReviewScenarioService.class);
    private final DocumentCatalogService catalog = mock(DocumentCatalogService.class);
    private final DroolsEvalService rules = mock(DroolsEvalService.class);
    private final AuditEngine engine = mock(AuditEngine.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DocumentReviewService reviews = mock(DocumentReviewService.class);
    private final AttachmentExtractionService attachments = mock(AttachmentExtractionService.class);
    private final DecisionViewAssembler decisionView = mock(DecisionViewAssembler.class);
    private final PredicateDerivedEvaluator predicateDerived = mock(PredicateDerivedEvaluator.class);
    private final MaterialChecklistService checklist = mock(MaterialChecklistService.class);

    private final DocumentAuditService service = new DocumentAuditService(documents, records, scenarios,
            catalog, rules, engine, jdbc, reviews, attachments, decisionView, predicateDerived,
            new EntryGateService("classpath:entry-requirements.yml"), checklist);

    private BizDocument doc(String formJson) {
        BizDocument doc = new BizDocument();
        doc.setId(1L);
        doc.setScenario("lease");
        doc.setLibraryId(5L);
        doc.setName("租赁单据");
        doc.setFormJson(formJson);
        return doc;
    }

    private void stubLeaseDoc(BizDocument doc) {
        when(documents.selectById(1L)).thenReturn(doc);
        DocumentLibrary lib = new DocumentLibrary();
        lib.setId(5L);
        lib.setLeaseSegment("COLLECTIVE");
        when(catalog.requireLibrary(5L)).thenReturn(lib);
    }

    private static BizDocumentFile file(String slot) {
        BizDocumentFile f = new BizDocumentFile();
        f.setSlot(slot);
        f.setFileName("a.pdf");
        return f;
    }

    @Test
    void renewalMissingPrevContractIsRejectedBeforeAnyWork() {
        stubLeaseDoc(doc("{\"isRenewal\":true}"));
        when(reviews.filesOf(1L)).thenReturn(List.of(file("contract")));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.audit(1L));
        assertTrue(ex.getMessage().contains("续租必须同时提供本次续租合同和上一次租赁合同"));
        verifyNoInteractions(scenarios, engine, attachments, decisionView, records);
    }

    @Test
    void renewalWithBothContractsPassesGateEvenWithoutAppraisal() {
        stubLeaseDoc(doc("{\"isRenewal\":true}"));
        when(reviews.filesOf(1L)).thenReturn(List.of(file("contract"), file("prev_contract")));
        when(scenarios.matching(5L, "COLLECTIVE")).thenReturn(List.of());

        // 通过门禁后才进入场景匹配；没有勾选场景时在后续环节拒绝
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.audit(1L));
        assertTrue(ex.getMessage().contains("审核场景"));
        verify(scenarios).matching(5L, "COLLECTIVE");
        verifyNoInteractions(records);
    }

    @Test
    void nonRenewalPassesWithoutContracts() {
        stubLeaseDoc(doc("{\"isRenewal\":false}"));
        when(reviews.filesOf(1L)).thenReturn(List.of());
        when(scenarios.matching(5L, "COLLECTIVE")).thenReturn(List.of());

        assertThrows(IllegalArgumentException.class, () -> service.audit(1L));
        verify(scenarios).matching(5L, "COLLECTIVE");
    }
}
