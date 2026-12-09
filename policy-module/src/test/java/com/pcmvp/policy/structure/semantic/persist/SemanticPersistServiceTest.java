package com.pcmvp.policy.structure.semantic.persist;

import com.pcmvp.policy.structure.parser.DocumentNode;
import com.pcmvp.policy.structure.parser.ParserDiagnostics;
import com.pcmvp.policy.structure.parser.ShadowParseResult;
import com.pcmvp.policy.structure.parser.ShadowParseService;
import com.pcmvp.policy.structure.parser.persist.ShadowPersistService;
import com.pcmvp.policy.structure.semantic.LeaseSemanticAnalyzer;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SemanticPersistServiceTest {

    @Test
    void persistsRoleAndNormWithoutClauseItem() {
        ShadowParseService parseService = mock(ShadowParseService.class);
        ShadowPersistService shadowPersist = mock(ShadowPersistService.class);
        DocumentRoleShadowMapper roleMapper = mock(DocumentRoleShadowMapper.class);
        DocumentNormShadowMapper normMapper = mock(DocumentNormShadowMapper.class);
        String text = "单位不得将已被依法查封的物业对外出租。";
        DocumentNode node = new DocumentNode(16L, 9L, "16:第6条:1", "第六条",
                "16:第6条:1/p1", null, DocumentNode.PARAGRAPH, 1, "", null, 1,
                0, text.length(), text, List.of());
        when(parseService.parsePolicy(16L, null)).thenReturn(new ShadowParseResult(
                16L, List.of(node), new ParserDiagnostics(1, 1, 0, 0, 0, 0, "lease-structure-2", "lease-default")));
        when(shadowPersist.persist(16L, null)).thenReturn(new ShadowPersistService.PersistSummary(
                8L, 16L, "lease-default", "lease-structure-2", 1, 1, 0));

        SemanticPersistService service = new SemanticPersistService(
                parseService, shadowPersist,
                new LeaseSemanticAnalyzer(new SemanticLexiconRegistry("classpath:semantic-roles.yml")),
                roleMapper, normMapper);
        SemanticPersistService.Summary summary = service.persist(16L, null);

        assertEquals(8L, summary.runId());
        assertEquals(1, summary.roles());
        assertEquals(1, summary.norms());
        verify(roleMapper).insert(any(DocumentRoleShadow.class));
        verify(normMapper).insert(any(DocumentNormShadow.class));
    }
}
