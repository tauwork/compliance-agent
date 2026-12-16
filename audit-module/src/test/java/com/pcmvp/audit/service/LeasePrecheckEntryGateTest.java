package com.pcmvp.audit.service;

import com.pcmvp.audit.domain.LeaseDeclaration;
import com.pcmvp.audit.mapper.LeaseDeclarationMapper;
import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.DecisionViewAssembler;
import com.pcmvp.rule.service.EntryGateService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** 预审提交入口门禁：续租缺任一必传槽位 → 400 且不落库、不生成预审意见。 */
class LeasePrecheckEntryGateTest {

    private final LeaseDeclarationMapper declMapper = mock(LeaseDeclarationMapper.class);
    private final AuditEngine engine = mock(AuditEngine.class);
    private final PrecheckSupport support = mock(PrecheckSupport.class);
    private final MaterialRowWriter materialRows = mock(MaterialRowWriter.class);
    private final DecisionViewAssembler decisionView = mock(DecisionViewAssembler.class);
    private final LeasePrecheckService service = new LeasePrecheckService(
            declMapper, engine, support, materialRows, decisionView, null,
            new EntryGateService("classpath:entry-requirements.yml"));

    private static LeaseDeclaration declaration(List<String> slots) {
        LeaseDeclaration d = new LeaseDeclaration();
        d.setAssetName("某商铺");
        d.setLeaseSegment("COLLECTIVE");
        d.setIsRenewal(true);
        d.setAttachmentSlots(slots);
        return d;
    }

    @Test
    void renewalWithoutPrevContractIsRejectedBeforeInsert() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submit(declaration(List.of("contract"))));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        assertEquals("续租必须同时提供本次续租合同和上一次租赁合同", ex.getReason());
        verifyNoInteractions(declMapper, materialRows, engine, support, decisionView);
    }

    @Test
    void renewalWithoutAnySlotIsRejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submit(declaration(List.of())));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verifyNoInteractions(declMapper, engine, support);
    }

    @Test
    void unknownSlotIsRejected() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submit(declaration(List.of("contract", "prev_contract", "bogus"))));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verifyNoInteractions(declMapper, engine, support);
    }
}
