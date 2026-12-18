package com.pcmvp.policy.service;

import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.domain.RuleContentEquivalence;
import com.pcmvp.policy.mapper.RuleContentEquivalenceMapper;
import com.pcmvp.rule.service.ContentEquivalence;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuleContentEquivalenceServiceTest {

    private final RuleContentEquivalenceMapper mapper = mock(RuleContentEquivalenceMapper.class);
    private final DeepSeekClient llm = mock(DeepSeekClient.class);
    private final RuleContentEquivalenceService service = new RuleContentEquivalenceService(mapper, llm);

    @Test
    void cachedEquivalentVerdictIsReusedWithoutLlmCall() {
        RuleContentEquivalence row = new RuleContentEquivalence();
        row.setVerdict("EQUIVALENT");
        when(mapper.selectOne(any())).thenReturn(row);

        assertTrue(service.equivalent("书面租赁合同", "资产现状", "财产现状"));

        verify(llm, never()).chat(anyString(), anyString(), anyString());
        verify(mapper, never()).insert(any(RuleContentEquivalence.class));
    }

    @Test
    void cacheMissCallsLlmAndPersistsVerdict() {
        when(mapper.selectOne(any())).thenReturn(null);
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(eq("content_equivalence"), anyString(), anyString()))
                .thenReturn("{\"results\":[{\"id\":1,\"verdict\":\"EQUIVALENT\",\"reason\":\"同义\"}]}");

        assertTrue(service.equivalent("书面租赁合同", "资产现状", "财产现状"));

        ArgumentCaptor<RuleContentEquivalence> captor = ArgumentCaptor.forClass(RuleContentEquivalence.class);
        verify(mapper).insert(captor.capture());
        assertEquals("EQUIVALENT", captor.getValue().getVerdict());
        assertEquals("同义", captor.getValue().getRationale());
        verify(llm, times(1)).chat(eq("content_equivalence"), anyString(), anyString());
    }

    @Test
    void prefetchJudgesMultiplePairsInOneCall() {
        when(mapper.selectList(any())).thenReturn(List.of());
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(eq("content_equivalence"), anyString(), anyString()))
                .thenReturn("{\"results\":["
                        + "{\"id\":1,\"verdict\":\"EQUIVALENT\",\"reason\":\"同义\"},"
                        + "{\"id\":2,\"verdict\":\"NOT_EQUIVALENT\",\"reason\":\"不同要求\"}]}");

        service.prefetch(List.of(
                new ContentEquivalence.Query("书面租赁合同", "资产现状", "财产现状"),
                new ContentEquivalence.Query("书面租赁合同", "租赁用途", "租赁期限")));

        verify(llm, times(1)).chat(eq("content_equivalence"), anyString(), anyString());
        ArgumentCaptor<RuleContentEquivalence> captor = ArgumentCaptor.forClass(RuleContentEquivalence.class);
        verify(mapper, times(2)).insert(captor.capture());
        assertEquals(List.of("EQUIVALENT", "NOT_EQUIVALENT"),
                captor.getAllValues().stream().map(RuleContentEquivalence::getVerdict).toList());
    }

    @Test
    void llmUnavailableDegradesToNotEquivalentWithoutCaching() {
        when(mapper.selectOne(any())).thenReturn(null);
        when(llm.isConfigured()).thenReturn(false);

        assertFalse(service.equivalent("书面租赁合同", "资产现状", "财产现状"));

        verify(llm, never()).chat(anyString(), anyString(), anyString());
        verify(mapper, never()).insert(any(RuleContentEquivalence.class));
    }

    @Test
    void uncertainVerdictIsPersistedButNotEquivalent() {
        when(mapper.selectOne(any())).thenReturn(null);
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(eq("content_equivalence"), anyString(), anyString()))
                .thenReturn("{\"results\":[{\"id\":1,\"verdict\":\"UNCERTAIN\",\"reason\":\"无法确定\"}]}");

        assertFalse(service.equivalent("书面租赁合同", "资产现状", "财产现状"));

        ArgumentCaptor<RuleContentEquivalence> captor = ArgumentCaptor.forClass(RuleContentEquivalence.class);
        verify(mapper).insert(captor.capture());
        assertEquals("UNCERTAIN", captor.getValue().getVerdict());
    }

    @Test
    void identicalMaterialNameIsEquivalentWithoutLlmCall() {
        assertTrue(service.materialEquivalent("租赁合同", " 租赁合同 "));
        verify(llm, never()).chat(anyString(), anyString(), anyString());
        verify(mapper, never()).insert(any(RuleContentEquivalence.class));
    }

    @Test
    void cachedMaterialEquivalentVerdictIsReusedWithoutLlmCall() {
        RuleContentEquivalence row = new RuleContentEquivalence();
        row.setVerdict("EQUIVALENT");
        when(mapper.selectOne(any())).thenReturn(row);

        assertTrue(service.materialEquivalent("书面租赁合同", "租赁合同"));

        verify(llm, never()).chat(anyString(), anyString(), anyString());
        verify(mapper, never()).insert(any(RuleContentEquivalence.class));
    }

    @Test
    void materialCacheMissCallsLlmAndPersistsVerdict() {
        when(mapper.selectOne(any())).thenReturn(null);
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(eq("material_equivalence"), anyString(), anyString()))
                .thenReturn("{\"results\":[{\"id\":1,\"verdict\":\"EQUIVALENT\",\"reason\":\"同一合同\"}]}");

        assertTrue(service.materialEquivalent("书面租赁合同", "租赁合同"));

        ArgumentCaptor<RuleContentEquivalence> captor = ArgumentCaptor.forClass(RuleContentEquivalence.class);
        verify(mapper).insert(captor.capture());
        assertEquals("EQUIVALENT", captor.getValue().getVerdict());
        assertEquals("同一合同", captor.getValue().getRationale());
        verify(llm, times(1)).chat(eq("material_equivalence"), anyString(), anyString());
    }

    @Test
    void prefetchMaterialsJudgesMultiplePairsInOneCall() {
        when(mapper.selectList(any())).thenReturn(List.of());
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(eq("material_equivalence"), anyString(), anyString()))
                .thenReturn("{\"results\":["
                        + "{\"id\":1,\"verdict\":\"EQUIVALENT\",\"reason\":\"同一合同\"},"
                        + "{\"id\":2,\"verdict\":\"NOT_EQUIVALENT\",\"reason\":\"不同材料\"}]}");

        service.prefetchMaterials(List.of(
                new ContentEquivalence.MaterialQuery("书面租赁合同", "租赁合同"),
                new ContentEquivalence.MaterialQuery("招租方案", "租赁方案")));

        verify(llm, times(1)).chat(eq("material_equivalence"), anyString(), anyString());
        ArgumentCaptor<RuleContentEquivalence> captor = ArgumentCaptor.forClass(RuleContentEquivalence.class);
        verify(mapper, times(2)).insert(captor.capture());
        assertEquals(List.of("EQUIVALENT", "NOT_EQUIVALENT"),
                captor.getAllValues().stream().map(RuleContentEquivalence::getVerdict).toList());
    }
}
