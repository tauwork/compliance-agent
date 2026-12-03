package com.pcmvp.app.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 报告分组的纯计算测试：不连库、不启 Spring 上下文。 */
class EvalControllerReportGroupingTest {

    @Test
    void groupsByExperimentLlmAndCell() {
        Map<String, Object> grouped = EvalController.groupReport(List.of(
                row("E1", "none"), row("E1", "DeepSeek"), row("E2", "none")), new ObjectMapper());

        @SuppressWarnings("unchecked")
        Map<String, Object> byExperiment = (Map<String, Object>) grouped.get("by_experiment");
        @SuppressWarnings("unchecked")
        Map<String, Object> byLlm = (Map<String, Object>) grouped.get("by_llm");
        @SuppressWarnings("unchecked")
        Map<String, Object> byCell = (Map<String, Object>) grouped.get("by_cell");
        @SuppressWarnings("unchecked")
        Map<String, Object> llmAnswer = (Map<String, Object>) grouped.get("llm_answer_summary");

        assertEquals(List.of("E1", "E2"), List.copyOf(byExperiment.keySet()));
        assertEquals(List.of("none", "DeepSeek"), List.copyOf(byLlm.keySet()));
        // 三行是三个不同的 (档位,LLM) 单元：E1/none、E1/DeepSeek、E2/none。
        // team-lead 指令里写 by_cell 2 键，与"按 experimentLabel+llmLabel 分组"的定义不符，
        // 按代码实际语义这里是 3 键（已在交付报告里单列说明）。
        assertEquals(List.of("E1 / none", "E1 / DeepSeek", "E2 / none"), List.copyOf(byCell.keySet()));
        assertEquals(1, llmAnswer.get("n_cases"));
        assertEquals("java-casejudge-1.0", grouped.get("scoreVersion"));
    }

    @Test
    void noLlmRowsReturnsExplicitNotApplicable() {
        Map<String, Object> grouped = EvalController.groupReport(
                List.of(row("E1", "none"), row("E2", "none")), new ObjectMapper());
        @SuppressWarnings("unchecked")
        Map<String, Object> llmAnswer = (Map<String, Object>) grouped.get("llm_answer_summary");

        assertEquals(0, llmAnswer.get("n_cases"));
        assertEquals(false, llmAnswer.get("applicable"));
        assertEquals("本次 run 没有 LLM 档", llmAnswer.get("reason"));
        assertFalse(llmAnswer.containsKey("recall_any"));
    }

    @Test
    void rowsWithoutVerdictAreSkipped() {
        Map<String, Object> grouped = EvalController.groupReport(List.of(
                row("E1", "DeepSeek"), new LinkedHashMap<>()), new ObjectMapper());
        @SuppressWarnings("unchecked")
        Map<String, Object> llmAnswer = (Map<String, Object>) grouped.get("llm_answer_summary");
        assertEquals(1, llmAnswer.get("n_cases"));
        assertTrue(((Map<?, ?>) grouped.get("by_cell")).size() == 1);
    }

    @Test
    void plannedRequestsCountsLlmTrialsWithoutRepeatAndWarmupPerTrial() {
        Map<String, Object> exp = new LinkedHashMap<>();
        exp.put("repeat", 3);
        exp.put("warmup", 2);
        Map<String, Object> noLlm = new LinkedHashMap<>();
        noLlm.put("caseCount", 60);
        noLlm.put("llmProviderId", null);
        Map<String, Object> llm = new LinkedHashMap<>();
        llm.put("caseCount", 60);
        llm.put("llmProviderId", 7);
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("experiment", exp);
        snap.put("trials", List.of(noLlm, llm));

        // 60×3（无 LLM 档 repeat 生效）+ 60×1（LLM 档强制 repeat=1）+ 2 trial × 2 warmup
        assertEquals(244L, EvalController.plannedRequestsOf(snap, 2, 60, null, null));
    }

    @Test
    void plannedRequestsFallsBackToSimpleFormulaWithoutSnapshot() {
        // 2 × 60 × 3 + 2 × 2
        assertEquals(364L, EvalController.plannedRequestsOf(null, 2, 60, 3, 2));
        assertEquals(null, EvalController.plannedRequestsOf(null, null, 60, 3, 2));
    }

    @Test
    void runMetaKeepsNullDistinctFromZero() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 3);
        row.put("experiment_id", 2);
        row.put("status", "completed");
        row.put("voided", false);
        row.put("void_reason", null);
        row.put("wall_ms", 1172000L);
        row.put("planned_trial_count", 6);
        row.put("trial_count", 6);
        row.put("planned_case_count", 360);
        row.put("executed_case_count", 360);
        row.put("skipped_case_count", 0);
        row.put("golden_version", "v3");

        Map<String, Object> meta = EvalController.runMeta(row, null);
        assertEquals(3, meta.get("runId"));
        assertEquals(false, meta.get("voided"));
        assertEquals(1172000L, meta.get("wallMs"));
        // 实验表补齐前保持 null，不能兜成 0
        assertEquals(null, meta.get("repeat"));
        assertEquals(2160L, meta.get("plannedRequests")); // 6 × 360 × 1（repeat 缺失按 1）+ 0 warmup
    }

    private static Map<String, Object> row(String tier, String llm) {
        Map<String, Object> verdict = new LinkedHashMap<>();
        verdict.put("id", "Q1");
        verdict.put("expectAction", "recall");
        verdict.put("recallAny", true);
        verdict.put("recallAll", true);
        verdict.put("mrrAt5", 1.0);
        verdict.put("ndcgAt5", 1.0);
        verdict.put("sourcesReturned", 1);
        verdict.put("sourcesDistinct", 1);
        verdict.put("mode", "demo-fallback");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("experimentLabel", tier);
        row.put("llmLabel", llm);
        row.put("scoreVersion", "java-casejudge-1.0");
        // groupReport 接的是 caseResults 的形态：verdict 是已反序列化的 JSONB 对象。
        row.put("verdict", new ObjectMapper().convertValue(verdict, Map.class));
        return row;
    }
}
