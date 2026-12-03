package com.pcmvp.agent.service;

import com.pcmvp.agent.chat.ChatProperties;
import com.pcmvp.agent.chat.ChatRecallService;
import com.pcmvp.agent.domain.AgentConversation;
import com.pcmvp.agent.domain.AgentMessage;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code ChatService} 的评测入口：{@code searchParams == null} 必须与改造前完全同路，
 * 非 null 时必须走带参数的召回并回显 {@code evalContext}。
 *
 * <p>这个类存在的理由是两个具体的失效模式：
 * <ol>
 *   <li>把 null 分支也改成带参数的调用 —— 普通对话的检索形状会悄悄跟环境默认值脱钩；</li>
 *   <li>{@code evalContext} 用 {@code Map.of} 拼 —— {@code retrievalMode}/{@code gateReason}
 *       为 null 时在运行期抛 NPE，而最容易为 null 的恰恰是 legacy 对照组 E1。</li>
 * </ol>
 */
class ChatServiceEvalContextTest {

    private ChatRecallService recallService;
    private ChatService service;

    @BeforeEach
    void setUp() {
        recallService = mock(ChatRecallService.class);
        DeepSeekClient llm = mock(DeepSeekClient.class);
        ChatHistoryService history = mock(ChatHistoryService.class);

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

    /** 检索模式与门禁原因都为 null 的结果 —— 就是 legacy 分支真实的样子。 */
    private static ChatRecallService.RecallResult nullMetaResult() {
        return new ChatRecallService.RecallResult(List.of(), 1, 1, 0, null, 0.0);
    }

    @Test
    void nullParamsKeepsLegacyCallPathAndHidesEvalContext() {
        when(recallService.recall(anyLong(), anyString())).thenReturn(nullMetaResult());

        Map<String, Object> out = service.chat(1L, null, "什么情况下可以免于进场", false);

        assertFalse(out.containsKey("evalContext"), "普通对话不该看到 18 个参数");
        verify(recallService).recall(anyLong(), anyString());
        verify(recallService, never()).recall(anyLong(), anyString(), any(SearchParams.class));
    }

    @Test
    void fourArgOverloadAlsoTakesNullPath() {
        when(recallService.recall(anyLong(), anyString())).thenReturn(nullMetaResult());

        service.chat(1L, null, "什么情况下可以免于进场", true);

        verify(recallService).recall(anyLong(), anyString());
        verify(recallService, never()).recall(anyLong(), anyString(), any(SearchParams.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void paramsPathUsesOverloadAndEchoesEvalContext() {
        ChatRecallService.RecallResult r = nullMetaResult();
        when(recallService.recall(anyLong(), anyString(), any(SearchParams.class))).thenReturn(r);

        SearchProperties p = new SearchProperties();
        SearchParams params = SearchParams.of(p).with(Map.of("mode", "hybrid", "gateThreshold", 0.05));

        Map<String, Object> out = service.chat(1L, null, "什么情况下可以免于进场", false, params);

        // 走的是带 params 的入口，且传的就是同一个实例（不是又 of(props) 了一遍）
        ArgumentCaptor<SearchParams> cap = ArgumentCaptor.forClass(SearchParams.class);
        verify(recallService).recall(anyLong(), anyString(), cap.capture());
        assertEquals(0.05, cap.getValue().gateThreshold(), "传给召回的必须是调用方给的参数");

        Map<String, Object> ctx = (Map<String, Object>) out.get("evalContext");
        assertNotNull(ctx, "评测路径必须回显 evalContext");
        assertEquals("hybrid", ctx.get("effectivePath"));
        assertEquals(18, ((Map<String, Object>) ctx.get("params")).size(),
                "params 必须是 18 键全量，否则审计读不出完整参数");
        assertEquals(0, ctx.get("candidateCount"));
    }

    /** 核心用例：retrievalMode 与 gateReason 都为 null 时不得抛 NPE。 */
    @Test
    @SuppressWarnings("unchecked")
    void nullRetrievalModeAndGateReasonDoNotThrow() {
        when(recallService.recall(anyLong(), anyString(), any(SearchParams.class)))
                .thenReturn(nullMetaResult());

        SearchParams legacy = SearchParams.of(new SearchProperties()).with(Map.of("mode", "legacy"));

        Map<String, Object> out = service.chat(1L, null, "什么情况下可以免于进场", false, legacy);

        Map<String, Object> ctx = (Map<String, Object>) out.get("evalContext");
        assertNotNull(ctx);
        assertEquals("legacy", ctx.get("effectivePath"));
        assertNull(ctx.get("retrievalMode"), "legacy 没有 hybrid 的 mode 串，应为 null 而不是抛异常");
        assertNull(ctx.get("gateReason"), "legacy 不跑 gate，应为 null 而不是抛异常");
        assertTrue(ctx.containsKey("gateReason"), "键必须在，值为 null；缺键会被审计读成“没这一项”");
        assertTrue(ctx.containsKey("retrievalMode"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyQuestionStillEchoesEvalContext() {
        SearchParams params = SearchParams.of(new SearchProperties());

        Map<String, Object> out = service.chat(1L, null, "   ", false, params);

        Map<String, Object> ctx = (Map<String, Object>) out.get("evalContext");
        assertNotNull(ctx, "空问题提前返回时也要带 evalContext，否则执行器统计“已执行”会缺一条参数记录");
        assertEquals("legacy", ctx.get("effectivePath"));  // 环境默认 mode=legacy
        assertEquals(0, ctx.get("candidateCount"));
        assertNull(ctx.get("retrievalMode"));
        verify(recallService, never()).recall(anyLong(), anyString(), any(SearchParams.class));
    }

    // ============ params（原文）与 resolved（实际生效）必须两段分开、同时可读 ============

    /**
     * `" SHADOW "`：原文与生效值不同，两段都必须能在同一个响应里读到。
     * <p>这正是"一个字段叫 effectiveParams 却装原文"会出事的地方。
     */
    @Test
    @SuppressWarnings("unchecked")
    void paramsKeepsRawValueWhileResolvedNormalizes() {
        when(recallService.recall(anyLong(), anyString(), any(SearchParams.class)))
                .thenReturn(nullMetaResult());

        SearchParams params = SearchParams.of(new SearchProperties())
                .with(Map.of("mode", "hybrid", "gateMode", " SHADOW "));

        Map<String, Object> out = service.chat(1L, null, "什么情况下可以免于进场", false, params);
        Map<String, Object> ctx = (Map<String, Object>) out.get("evalContext");
        Map<String, Object> raw = (Map<String, Object>) ctx.get("params");
        Map<String, Object> resolved = (Map<String, Object>) ctx.get("resolved");

        assertEquals(" SHADOW ", raw.get("gateMode"), "params 必须存配置原文，供复现“当时配的是什么”");
        assertEquals("shadow", resolved.get("gateMode"), "resolved 必须是归一化后的实际生效值");
        assertEquals(18, raw.size(), "params 仍是 18 键全量");
        assertTrue(resolved.containsKey("gateMode") && raw.containsKey("gateMode"),
                "两段必须同时存在：只给原文读不出生效值，只给生效值读不出配置");
        assertEquals("hybrid", resolved.get("path"));
    }

    /**
     * `"bogus"`：配置原文非法、运行时被 {@code normalizedGateMode()} 兜底成 off。
     * <p>这条直接证明"名字没说谎"——旧字段名 {@code effectiveParams} 在这一行会骗人。
     */
    @Test
    @SuppressWarnings("unchecked")
    void bogusGateModeShowsRawInParamsAndOffInResolved() {
        when(recallService.recall(anyLong(), anyString(), any(SearchParams.class)))
                .thenReturn(nullMetaResult());

        SearchParams params = SearchParams.of(new SearchProperties()).with(Map.of("gateMode", "bogus"));

        Map<String, Object> out = service.chat(1L, null, "什么情况下可以免于进场", false, params);
        Map<String, Object> ctx = (Map<String, Object>) out.get("evalContext");
        Map<String, Object> raw = (Map<String, Object>) ctx.get("params");
        Map<String, Object> resolved = (Map<String, Object>) ctx.get("resolved");

        assertEquals("bogus", raw.get("gateMode"), "原文就该是 bogus，审计要能看到有人配了个非法值");
        assertEquals("off", resolved.get("gateMode"),
                "运行时实际是 off（normalizedGateMode 兜底）；若这里也返回 bogus，说明 resolved 直接抄了原文");
        assertNotEquals(raw.get("gateMode"), resolved.get("gateMode"),
                "这两段存在的唯一意义就是它们可以不同");
    }
}
