package com.pcmvp.agent.service;

import com.pcmvp.agent.chat.ChatHit;
import com.pcmvp.agent.chat.ChatProperties;
import com.pcmvp.agent.chat.ChatRecallService;
import com.pcmvp.agent.chat.ChatSource;
import com.pcmvp.agent.chat.ChatTimings;
import com.pcmvp.agent.domain.AgentConversation;
import com.pcmvp.agent.domain.AgentMessage;
import com.pcmvp.agent.retrieval.RetrievalTimings;
import com.pcmvp.llm.DeepSeekClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCitationTest {

    private ChatRecallService recallService;
    private DeepSeekClient llm;
    private ChatHistoryService history;
    private ChatService service;

    @BeforeEach
    void setUp() {
        recallService = mock(ChatRecallService.class);
        llm = mock(DeepSeekClient.class);
        history = mock(ChatHistoryService.class);

        ChatProperties props = new ChatProperties();
        props.setMinScore(2.0);
        props.setMaxSources(5);
        props.setMaxContextChars(12000);
        service = new ChatService(recallService, props, llm, history);

        AgentConversation conv = new AgentConversation();
        conv.setId(5L);
        when(history.create(anyLong(), anyString())).thenReturn(conv);
        when(history.recent(anyLong(), anyInt())).thenReturn(List.of());
        when(history.addAssistant(anyLong(), anyString(), anyString(), anyString(), anyInt()))
                .thenAnswer(inv -> {
                    AgentMessage m = new AgentMessage();
                    m.setId(99L);
                    m.setConversationId(inv.getArgument(0));
                    m.setContent(inv.getArgument(1));
                    m.setSources(inv.getArgument(2));
                    m.setMode(inv.getArgument(3));
                    return m;
                });
    }

    @Test
    @SuppressWarnings("unchecked")
    void sourcesAreNumberedInContextOrderAndPromptUsesSameNumbers() {
        when(recallService.recall(anyLong(), anyString())).thenReturn(new ChatRecallService.RecallResult(
                List.of(
                        hit(301L, "第八条", 88L, "clause", 1, "第八条", "12", 6.0, "应进场交易"),
                        hit(null, null, 90L, "table", 1, "金额门槛", "13", 3.6, "一百万元以上")),
                -1, 1, 2, "chunk", 6.0));
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(anyString(), anyString(), anyString())).thenReturn("应当进场[1]，金额门槛见[2]。");

        Map<String, Object> out = service.chat(1L, null, "进场条件");

        assertEquals("deepseek", out.get("mode"));
        List<ChatSource> sources = (List<ChatSource>) out.get("sources");
        assertEquals(2, sources.size());
        assertEquals(1, sources.get(0).index());
        assertEquals(2, sources.get(1).index());
        assertEquals("第八条", sources.get(0).clauseNo());
        assertEquals("table", sources.get(1).unitType());
        assertEquals("金额门槛", sources.get(1).heading());

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llm).chat(anyString(), anyString(), prompt.capture());
        assertTrue(prompt.getValue().indexOf("[1]") < prompt.getValue().indexOf("[2]"));
        assertTrue(prompt.getValue().contains("依据条款："));
    }

    @Test
    @SuppressWarnings("unchecked")
    void noHitDoesNotCallLlmAndReturnsEmptySources() {
        when(recallService.recall(anyLong(), anyString())).thenReturn(
                new ChatRecallService.RecallResult(List.of(), 2, 1, 0, "chunk", 1.0));

        Map<String, Object> out = service.chat(1L, null, "完全无关的问题");

        assertEquals("no-hit", out.get("mode"));
        assertEquals(List.of(), out.get("sources"));
        assertEquals("未在政策库中检索到足够依据。请换一个问法，或联系合规部门确认。", out.get("answer"));
        verify(llm, never()).chat(anyString(), anyString(), anyString());
    }

    @Test
    void fallbackAnswerAlsoCarriesCitationIndex() {
        when(recallService.recall(anyLong(), anyString())).thenReturn(new ChatRecallService.RecallResult(
                List.of(hit(301L, "第八条", 88L, "clause", 1, "第八条", "12", 6.0, "应进场交易")),
                -1, 1, 1, "chunk", 6.0));
        when(llm.isConfigured()).thenReturn(false);

        Map<String, Object> out = service.chat(1L, null, "进场条件");

        assertEquals("demo-fallback", out.get("mode"));
        assertTrue(((String) out.get("answer")).startsWith("根据 [1]《测试政策》第八条："));
    }

    @Test
    void unrelatedQuestionDoesNotBorrowPreviousQuestion() {
        AgentMessage prev = new AgentMessage();
        prev.setRole("user");
        prev.setContent("挂牌价可以低于评估值吗？");
        when(history.recent(anyLong(), anyInt())).thenReturn(List.of(prev));
        when(recallService.recall(anyLong(), anyString())).thenReturn(
                new ChatRecallService.RecallResult(List.of(), 1, 1, 1, "chunk", 0.0));

        Map<String, Object> out = service.chat(1L, null, "资产处置应该走什么流程？");

        assertEquals("no-hit", out.get("mode"));
        verify(recallService, times(1)).recall(anyLong(), anyString());
    }

    @Test
    void timingDebugReturnsStageTimingsWithoutChangingDefaultResponse() {
        when(recallService.recall(anyLong(), anyString())).thenReturn(
                new ChatRecallService.RecallResult(
                        List.of(hit(301L, "第八条", 88L, "clause", 1, "第八条", "12", 6.0, "租期不得超过五年")),
                        1, 1, 1, "chunk", 6.0, "off",
                        RetrievalTimings.empty().withTotalMs(12.5)));
        when(llm.isConfigured()).thenReturn(false);

        Map<String, Object> normal = service.chat(1L, null, "租期多久");
        Map<String, Object> debug = service.chat(1L, null, "租期多久", true);

        assertFalse(normal.containsKey("timings"));
        ChatTimings timings = (ChatTimings) debug.get("timings");
        assertTrue(timings != null);
        assertTrue(timings.chatTotalMs() >= 0);
        assertTrue(timings.retrievalMs() >= 0);
        assertEquals("chunk", timings.retrievalMode());
        assertEquals(12.5, timings.retrieval().totalMs(), 0.001);
    }

    @Test
    void pronounFollowUpStillBorrowsPreviousQuestion() {
        AgentMessage prev = new AgentMessage();
        prev.setRole("user");
        prev.setContent("租赁期限多久？");
        when(history.recent(anyLong(), anyInt())).thenReturn(List.of(prev));
        when(recallService.recall(anyLong(), anyString()))
                .thenReturn(new ChatRecallService.RecallResult(List.of(), 1, 1, 0, "chunk", 0.0))
                .thenAnswer(inv -> new ChatRecallService.RecallResult(
                        List.of(hit(301L, "第八条", 88L, "clause", 1, "第八条", "12", 6.0, "租期不得超过五年")),
                        1, 1, 1, "chunk", 6.0));
        when(llm.isConfigured()).thenReturn(false);

        Map<String, Object> out = service.chat(1L, null, "那它的有效期呢？");

        assertEquals("demo-fallback", out.get("mode"));
        verify(recallService, times(2)).recall(anyLong(), anyString());
        assertEquals(1, ((List<?>) out.get("sources")).size());
    }

    private static ChatHit hit(Long clauseId, String clauseNo, Long chunkId, String unitType,
                               int partNo, String heading, String page, double score, String content) {
        return new ChatHit(10L, "测试政策", clauseId, clauseNo, chunkId, null, partNo,
                unitType, heading, Integer.parseInt(page), content, score);
    }
}
