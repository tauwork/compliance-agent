package com.pcmvp.agent.retrieval;

import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 调试端点的"自曝其短"字段：{@code forcedPath} 与 {@code modeNote}。
 *
 * <p>债务 #4 的实质不是少个字段，而是<b>这个端点的行为不受 {@code SEARCH_MODE} 影响</b>。
 * 把 {@code SEARCH_MODE=legacy} 之后来问它，返回 {@code retrievalMode="hybrid:rrf"} ——
 * 调用方只会困惑"我明明设了 legacy"。所以响应必须自己说清"我是被强制成 hybrid 的"。
 */
class SearchDebugControllerTest {

    @Test
    void explainDeclaresForcedHybridPath() {
        HybridRecallService hybrid = mock(HybridRecallService.class);
        SearchProperties props = new SearchProperties();   // 默认 mode=legacy
        SearchDebugController c = new SearchDebugController(hybrid, props);

        when(hybrid.recall(anyLong(), anyString(), any(SearchParams.class)))
                .thenReturn(new HybridRecallService.HybridResult(
                        List.of(), 1, 2, 3, "hybrid:rrf", 0.0, "off"));

        Map<String, Object> out = c.explain(1L, "什么情况下可以免于进场");

        assertEquals("hybrid", out.get("forcedPath"),
                "端点必须自曝“被强制成哪条链”，否则 SEARCH_MODE=legacy 时 retrievalMode=hybrid:rrf 无法解释");
        String note = String.valueOf(out.get("modeNote"));
        assertTrue(note.contains("不经过 ChatRecallService 的 mode 分流"),
                "modeNote 必须说清绕过了分流，实际=" + note);
        assertTrue(note.contains("不得写入任何 E 基线"),
                "modeNote 必须禁止把该端点数据当基线，实际=" + note);
        assertEquals("hybrid:rrf", out.get("retrievalMode"), "原有字段不应被新字段影响");
    }

    /** 同时确认：端点传给检索的是"环境默认参数"，这正是 forcedPath 要说清的那件事。 */
    @Test
    void explainUsesEnvironmentDefaults() {
        HybridRecallService hybrid = mock(HybridRecallService.class);
        SearchProperties props = new SearchProperties();
        props.setGateThreshold(0.42);
        SearchDebugController c = new SearchDebugController(hybrid, props);

        when(hybrid.recall(anyLong(), anyString(), any(SearchParams.class)))
                .thenReturn(new HybridRecallService.HybridResult(
                        List.of(), 1, 0, 0, "hybrid", 0.0, "off"));

        c.explain(1L, "q");

        ArgumentCaptor<SearchParams> cap = ArgumentCaptor.forClass(SearchParams.class);
        verify(hybrid).recall(anyLong(), anyString(), cap.capture());
        assertEquals(0.42, cap.getValue().gateThreshold(), "端点应使用 SearchProperties 的环境值");
        assertEquals(false, cap.getValue().hybrid(), "环境默认 mode=legacy，故 params.hybrid() 为 false"
                + "——这正是需要在响应里解释“为什么 retrievalMode 仍是 hybrid”的原因");
    }
}
