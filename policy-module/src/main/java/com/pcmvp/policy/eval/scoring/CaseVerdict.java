package com.pcmvp.policy.eval.scoring;

import java.util.List;
import java.util.Map;

/**
 * {@code judge_case} 的单题输出：判定字段 + 需回填 {@code eval_case_result} 的快照字段。
 *
 * <p><b>所有可判定字段都是装箱类型</b>。{@code null} 的含义是「这题不适用该口径 / 分母为 0」，
 * 与 {@code false}、{@code 0} 严格不同。任何把分量改成 {@code boolean}/{@code int}/{@code double}
 * 的「简化」都会让这两类状态塌成一个值，而报表上每个数字看起来都合理。
 *
 * <p>{@code sources} / {@code answer} / {@code timings} / {@code attempts} / {@code clientMs}
 * 是输入回显或采集侧快照，不是判定产出；它们留在记录里是为了回填库与聚合 latency，
 * 对账时属于契约豁免键（见 expected 文件的 {@code _excluded}）。
 */
public record CaseVerdict(
        // ---- golden 展开 / 快照 ----
        String id,
        String cat,
        String q,
        String expectAction,
        String difficulty,
        String variant,
        String clauseKey,
        List<String> tags,
        String split,
        Boolean postFix,
        String cohort,
        String gapReason,
        Boolean forbidConfigured,
        Boolean forbidSourcesConfigured,
        String error,
        String mode,
        String retrievalMode,
        String gateReason,

        // ---- 输入回显（契约豁免，不参与逐字段对账）----
        List<ScoringInput.Source> sources,
        String answer,
        Map<String, Object> timings,
        Double clientMs,
        List<Attempt> attempts,

        // ---- 计数：恒有值，但仍用 Integer，不破坏「一个原始类型都不许有」 ----
        Integer sourcesReturned,
        Integer sourcesDistinct,
        Integer duplicateCount,
        String top1,
        Boolean zeroSources,

        // ---- 验证状态 ----
        Boolean verified,
        String unverifiedReason,
        String observedFailureReason,

        // ---- 可判定字段：null ≠ false ----
        Boolean refused,
        Boolean recallAny,
        Boolean recallAll,
        Boolean top1Hit,
        Boolean hitAt1,
        Boolean hitAt3,
        Boolean hitAt5,
        Double mrrAt5,
        Double ndcgAt5,

        // ---- 明细 ----
        List<Integer> missingGroups,
        List<String> polluted,
        List<String> forbiddenHits,
        String failureReason,
        List<String> failureSecondary,
        List<String> citations,
        List<String> invalidCitations,
        Map<String, Boolean> fieldHits,
        Repeat repeat
) {

    /**
     * 指令里写作 {@code refusal}；Python 报告里的键是 {@code refused}。
     * 保留这个别名，避免按不同名字 grep 时以为字段缺失。
     */
    public Boolean refusal() {
        return refused;
    }

    /** 一条 turn 级 attempt 行，与 Python {@code rec["attempts"]} 同形。 */
    public record Attempt(
            Integer run,
            Integer turn,
            String question,
            String status,
            Double clientMs,
            String mode,
            String retrievalMode,
            String gateReason,
            Map<String, Object> serverTimings,
            String error
    ) {
    }

    /** Python {@code rec["repeat"]}；client_ms 是耗时统计块，对账时只比 n。 */
    public record Repeat(
            Integer runs,
            Integer errors,
            List<String> top1Values,
            Boolean top1Stable,
            List<Double> clientMsValues,
            Aggregates.LatencyStats clientMs
    ) {
    }
}
