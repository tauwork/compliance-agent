package com.pcmvp.app.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.agent.service.ChatService;
import com.pcmvp.policy.eval.EvalExperimentService;
import com.pcmvp.policy.eval.EvalRunService;
import com.pcmvp.policy.eval.scoring.CaseVerdict;
import com.pcmvp.policy.eval.scoring.ScoringInput;
import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 常驻回归：证明"档位参数真的传到了 chat"，而不是只改了 SearchParams 定义、
 * 四个消费点仍读全局单例（此前出现过 9/18 参数注入的假基线事故）。
 *
 * <p>断言链是端到端的：TrialSpec.overrides → SearchParams → ChatService.chat →
 * 观测 → CaseJudge → saveCaseResult 的 verdict.sources。任一段断层都会让本测试挂掉。
 */
class EvalExecutionServiceTest {

    private static final String GOLDEN = """
            {"meta":{"version":"v3"},"cases":[
              {"id":"Q1","cat":"matrix","q":"测试题","expect_action":"recall",
               "expect_sources":[],"split":"dev"}
            ]}
            """;

    @Test
    void tierOverridesReachChatAndChangeStoredSources() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EvalRunService runs = mock(EvalRunService.class);
        EvalExperimentService experiments = mock(EvalExperimentService.class);
        ChatService chat = mock(ChatService.class);
        SearchProperties props = new SearchProperties();
        // V21 的 E1 只覆写 mode，fusionMode 的环境基线就是 legacy 部署的 "off"。
        // 固定它，使 E1 与 E4 的原始 fusionMode 也可逐字断言（不依赖 CI 环境变量）。
        props.setFusionMode("off");

        ArgumentCaptor<SearchParams> paramCaptor = ArgumentCaptor.forClass(SearchParams.class);
        ArgumentCaptor<Boolean> allowLlmCaptor = ArgumentCaptor.forClass(Boolean.class);
        when(chat.chat(eq(EvalRunService.EVAL_USER_ID), nullable(Long.class), anyString(), eq(true),
                any(SearchParams.class), anyBoolean())).thenAnswer(inv -> {
            SearchParams p = inv.getArgument(4);
            String q = inv.getArgument(2);
            if (EvalExecutionService.WARMUP_QUESTION.equals(q)) {
                return Map.of("answer", "预热完成", "sources", List.of(), "mode", "no-hit");
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("answer", "答案");
            // 故意让检索结果随档位变化：只有真的把 params 传进 chat，落库 sources 才会不同。
            String clause = p.fusionRrf() ? "第8条" : "第9条";
            r.put("sources", List.of(Map.of("policy", "政策A", "clauseNo", clause, "content", "正文")));
            r.put("mode", "demo-fallback");
            r.put("conversationId", 42L);
            r.put("timings", Map.of("chatTotalMs", 12.0, "retrievalMode", "lexical", "gateReason", "off"));
            return r;
        });

        EvalExecutionService service = new EvalExecutionService(
                jdbc, new ObjectMapper(), runs, experiments, chat, props);
        List<ScoringInput.GoldenCase> cases = service.parseGoldenCases(GOLDEN, "dev");
        assertEquals(1, cases.size());

        EvalRunService.TrialSpec e1 = new EvalRunService.TrialSpec(
                "E1", "E1 legacy 老链路", 10, "none", "无 LLM", null, false,
                Map.of("mode", "legacy"), null, "hash-e1");
        EvalRunService.TrialSpec e4 = new EvalRunService.TrialSpec(
                "E4", "E4 三路 RRF", 40, "none", "无 LLM", null, false,
                Map.of("mode", "hybrid", "fusionMode", "rrf", "gateMode", "off"),
                null, "hash-e4");

        service.executeTrial(1L, e1, SearchParams.of(props).with(e1.overrides()), cases, 1, 1, null);
        service.executeTrial(2L, e4, SearchParams.of(props).with(e4.overrides()), cases, 1, 1, null);

        // 每 trial 1 次 warmup + 1 次正式答题 = 4 次调用，全部带 params。
        verify(chat, times(4)).chat(eq(EvalRunService.EVAL_USER_ID), nullable(Long.class),
                anyString(), eq(true), paramCaptor.capture(), allowLlmCaptor.capture());
        List<SearchParams> got = paramCaptor.getAllValues();
        assertEquals(4, got.size());
        // 两个 trial 都是无 LLM 档：必须显式禁止调用模型，否则已启用的 DeepSeek
        // 会在有 sources 时被真实调用，产出标着 llm_label=none 的 deepseek 答案。
        assertTrue(allowLlmCaptor.getAllValues().stream().noneMatch(Boolean.TRUE::equals));
        assertEquals("legacy", got.get(0).mode());
        assertEquals("hybrid", got.get(2).mode());
        assertEquals("off", got.get(0).fusionMode());
        assertEquals("rrf", got.get(2).fusionMode());
        assertEquals("shadow", got.get(0).gateMode()); // 环境基线
        assertEquals("off", got.get(2).gateMode());     // 档位覆写
        assertNotEquals(got.get(0).resolvedView(), got.get(2).resolvedView());

        // 落库侧：两个档位的 verdict.sources 必须真的不同。
        ArgumentCaptor<CaseVerdict> verdictCaptor = ArgumentCaptor.forClass(CaseVerdict.class);
        verify(runs, times(2)).saveCaseResult(anyLong(), any(ScoringInput.class),
                verdictCaptor.capture(), any(), any());
        List<CaseVerdict> verdicts = verdictCaptor.getAllValues();
        assertEquals(2, verdicts.size());
        assertEquals("第9条", verdicts.get(0).sources().get(0).clauseNo());
        assertEquals("第8条", verdicts.get(1).sources().get(0).clauseNo());
        assertNotEquals(verdicts.get(0).top1(), verdicts.get(1).top1());
        assertTrue(verdicts.get(0).error() == null && verdicts.get(1).error() == null);
        verify(runs).markTrialStart(1L);
        verify(runs).markTrialStart(2L);
    }

    @Test
    void multiTurnQuestionUsesOneAttemptWithSharedConversation() {
        ChatService chat = mock(ChatService.class);
        EvalRunService runs = mock(EvalRunService.class);
        SearchProperties props = new SearchProperties();
        when(chat.chat(eq(EvalRunService.EVAL_USER_ID), nullable(Long.class), anyString(), eq(true),
                any(SearchParams.class), anyBoolean())).thenAnswer(inv -> Map.of(
                "answer", "答案", "sources", List.of(), "mode", "no-hit", "conversationId", 7L));
        EvalExecutionService service = new EvalExecutionService(
                mock(JdbcTemplate.class), new ObjectMapper(), runs, mock(EvalExperimentService.class),
                chat, props);
        List<ScoringInput.GoldenCase> cases = service.parseGoldenCases("""
                {"cases":[{"id":"Q2","cat":"hard","q":"上一轮|A|B","expect_action":"refuse",
                           "expect_sources":[],"split":"dev"}]}
                """, "dev");
        EvalRunService.TrialSpec spec = new EvalRunService.TrialSpec(
                "E1", "E1", 10, "none", "无 LLM", null, false, Map.of("mode", "legacy"), null, "h");
        List<CaseVerdict> verdicts = service.executeTrial(3L, spec, SearchParams.of(props), cases, 0, 1, null);
        assertEquals(1, verdicts.size());
        assertEquals(3, verdicts.get(0).attempts().size());
        // 第 2、3 个 turn 复用同一个 conversationId；第 1 个从 null 开始。
        ArgumentCaptor<Long> convCaptor = ArgumentCaptor.forClass(Long.class);
        verify(chat, times(3)).chat(eq(EvalRunService.EVAL_USER_ID), convCaptor.capture(),
                anyString(), eq(true), any(SearchParams.class), anyBoolean());
        assertEquals(null, convCaptor.getAllValues().get(0));
        assertEquals(7L, convCaptor.getAllValues().get(1));
        assertEquals(7L, convCaptor.getAllValues().get(2));
    }

    /**
     * 防退化：无 LLM 档必须传 allowLlm=false，LLM 档必须传 true。
     * 这条如果只测"网格展开成几行"，无法发现"报告标 none、实际调了 DeepSeek"的污染。
     */
    @Test
    void noLlmTrialForbidsModelCallWhileLlmTrialAllowsIt() {
        ChatService chat = mock(ChatService.class);
        EvalRunService runs = mock(EvalRunService.class);
        SearchProperties props = new SearchProperties();
        props.setFusionMode("off");
        when(chat.chat(eq(EvalRunService.EVAL_USER_ID), nullable(Long.class), anyString(), eq(true),
                any(SearchParams.class), anyBoolean())).thenAnswer(inv -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("answer", "答案");
            r.put("sources", List.of(Map.of("policy", "政策A", "clauseNo", "第1条", "content", "正文")));
            r.put("mode", "demo-fallback");
            r.put("conversationId", 42L);
            r.put("timings", Map.of("chatTotalMs", 1.0));
            return r;
        });

        EvalExecutionService service = new EvalExecutionService(
                mock(JdbcTemplate.class), new ObjectMapper(), runs, mock(EvalExperimentService.class),
                chat, props);
        List<ScoringInput.GoldenCase> cases = service.parseGoldenCases(GOLDEN, "dev");
        EvalRunService.TrialSpec noLlm = new EvalRunService.TrialSpec(
                "E1", "E1", 10, "none", "无 LLM", null, false, Map.of("mode", "legacy"), null, "h1");
        EvalRunService.TrialSpec withLlm = new EvalRunService.TrialSpec(
                "E1", "E1", 10, "DeepSeek", "DeepSeek", 1L, false, Map.of("mode", "legacy"), null, "h2");

        service.executeTrial(1L, noLlm, SearchParams.of(props).with(noLlm.overrides()), cases, 0, 1, null);
        service.executeTrial(2L, withLlm, SearchParams.of(props).with(withLlm.overrides()), cases, 0, 1, null);

        ArgumentCaptor<Boolean> allowCaptor = ArgumentCaptor.forClass(Boolean.class);
        verify(chat, times(2)).chat(eq(EvalRunService.EVAL_USER_ID), nullable(Long.class),
                anyString(), eq(true), any(SearchParams.class), allowCaptor.capture());
        assertEquals(List.of(false, true), allowCaptor.getAllValues());
    }
}
