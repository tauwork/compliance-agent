package com.pcmvp.policy.eval.scoring;

import java.util.List;
import java.util.Map;

/**
 * {@code judge_case} 的纯输入。三段：golden 用例、用于判分的 primary 观测、全部 runs。
 *
 * <p>字段口径逐字对应 {@code docs/eval/run_eval.py} 的 {@code judge_case(case, primary, runs)}。
 * 这里没有任何 Spring 依赖、没有 IO：调用方负责把 DB / JSON 里的行摊成这三个值。
 *
 * <p><b>命名说明</b>：Python 的参数叫 {@code case}，但 {@code case} 是 Java 关键字，
 * 故记录分量改名为 {@code caseSpec}；Python 的 {@code runs} 元素与 {@code primary} 是同一种
 * 观测形状（{@code _norm_attempt} 的输出），故共用 {@link Observation}。
 * 组件名与 Python 键名的对照见 {@code CaseJudgeParityTest} 的字段抽取表。
 *
 * <p><b>装箱铁律</b>：所有可判定 / 可缺失的数值字段一律用 {@link Boolean}/{@link Double}/
 * {@link Integer}。{@code null} = 没题可测（分母 0 / 不适用），{@code false}/{@code 0} = 测了没命中。
 */
public record ScoringInput(
        GoldenCase caseSpec,
        Observation primary,
        List<Observation> runs
) {

    /** golden 用例展开字段；字段名是 Java 风格，取值语义与 golden-set-v3.json 的 snake_case 键一致。 */
    public record GoldenCase(
            String id,
            String cat,
            String q,
            String expectAction,
            /** 必中组；每项自身 + alt 都是可接受项。空列表 ⇒ 该口径不适用（null 传播）。 */
            List<Expect> expectSources,
            String clauseKey,
            List<String> tags,
            String split,
            /** 键→字符串或字符串列表；列表表示「任一命中即合法」。 */
            Map<String, Object> expectFields,
            /** 精确禁入条款（policy 子串 + clauseNo 全等）。 */
            List<Expect> forbidSources,
            /** 跨域禁入政策标题子串（只看 policy，不看 clauseNo）。 */
            List<String> forbidPolicyContains,
            Boolean postFix,
            String gapReason,
            String difficulty,
            String variant,
            /** precondition 对象；satisfied 非 true 即按「未验证=不通过」处理。 */
            Map<String, Object> precondition
    ) {
    }

    /** 一个必中组 / 禁入条款；{@code alt} 可为 null。 */
    public record Expect(
            String policyContains,
            String clauseNo,
            List<Expect> alt
    ) {
    }

    /** 一次 attempt 的原始观测。error 非空即该 attempt 失败（自由文本，不做语义解析）。 */
    public record Observation(
            List<Source> sources,
            String answer,
            String mode,
            String retrievalMode,
            String gateReason,
            Map<String, Object> timings,
            Double clientMs,
            List<Turn> turns,
            String error
    ) {
    }

    /** 一条检索依据；顺序即排名，禁止排序/去重。content 只用于重复键。 */
    public record Source(
            String policy,
            String clauseNo,
            String content
    ) {
    }

    /** turn 级观测：attempts[] 与 latency 分组都读这一层，不读 run 层 timings。 */
    public record Turn(
            String question,
            String status,
            Double clientMs,
            String mode,
            String retrievalMode,
            String gateReason,
            Map<String, Object> serverTimings
    ) {
    }
}
