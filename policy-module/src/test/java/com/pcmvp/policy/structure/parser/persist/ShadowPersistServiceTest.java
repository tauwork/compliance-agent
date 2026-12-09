package com.pcmvp.policy.structure.parser.persist;

import com.pcmvp.policy.structure.parser.DocumentEdge;
import com.pcmvp.policy.structure.parser.DocumentNode;
import com.pcmvp.policy.structure.parser.ParserDiagnostics;
import com.pcmvp.policy.structure.parser.ShadowParseResult;
import com.pcmvp.policy.structure.parser.ShadowParseService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShadowPersistServiceTest {

    @Test
    void persistsRunNodesAndEdgesWithoutTouchingClauseItem() {
        ShadowParseService parseService = mock(ShadowParseService.class);
        DocumentParseRunMapper runMapper = mock(DocumentParseRunMapper.class);
        DocumentNodeShadowMapper nodeMapper = mock(DocumentNodeShadowMapper.class);
        DocumentEdgeShadowMapper edgeMapper = mock(DocumentEdgeShadowMapper.class);

        DocumentEdge edge = new DocumentEdge(DocumentEdge.REFERENCE, "（二）", 4, 7,
                "16:第1条:1/i2", DocumentEdge.RESOLVED);
        DocumentNode node = new DocumentNode(16L, 100L, "16:第1条:1", "第一条",
                "16:第1条:1/i1", null, DocumentNode.ITEM, 1, "（一）", 1, 1,
                0, 10, "测试正文；", List.of(edge));
        ParserDiagnostics diagnostics = new ParserDiagnostics(1, 1, 1, 0, 0, 0,
                "lease-structure-2", "lease-default");
        when(parseService.parsePolicy(16L, null))
                .thenReturn(new ShadowParseResult(16L, List.of(node), diagnostics));
        doAnswer(invocation -> {
            DocumentParseRun run = invocation.getArgument(0);
            run.setId(7L);
            return 1;
        }).when(runMapper).insert(any(DocumentParseRun.class));

        ShadowPersistService service = new ShadowPersistService(
                parseService, runMapper, nodeMapper, edgeMapper);
        ShadowPersistService.PersistSummary summary = service.persist(16L, null);

        assertEquals(7L, summary.runId());
        assertEquals(1, summary.nodeCount());
        assertEquals(1, summary.edgeCount());
        verify(nodeMapper).insert(any(DocumentNodeShadow.class));
        verify(edgeMapper).insert(any(DocumentEdgeShadow.class));
    }
}
