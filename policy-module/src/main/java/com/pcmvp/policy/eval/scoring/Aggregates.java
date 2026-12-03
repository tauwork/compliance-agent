package com.pcmvp.policy.eval.scoring;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * {@code run_eval.py} 聚合层的纯函数移植：{@code _rate}/{@code _mean}/{@code _scored}、
 * {@code percentile}/{@code latency_stats}，以及 {@code summary_a} 的 28 个键。
 *
 * <p><b>舍入只在本类实现</b>。Python 的 {@code round(x, n)} 是在 binary double 上半-even，
 * 因此唯一正确写法是 {@code new BigDecimal(double).setScale(n, HALF_EVEN)}——
 * 用 double 的精确二进制值构造，而不是 {@code BigDecimal.valueOf}（走 Double.toString，
 * 拿到十进制短串，会在 4 位上凭空造出不存在的 tie），也不是 {@code Math.round}（HALF_UP）。
 *
 * <p>六值对照：{@code 0.12315@4→0.1231}、{@code 0.12325@4→0.1232}、
 * {@code 0.12305@4→0.1231}、{@code 2.5e-4@4→0.0003}、{@code 2.675@2→2.67}、
 * {@code 2.5@0→2}。
 *
 * <p>分位数用 {@code pos=(n-1)*p} 线性插值（numpy 默认 / R type=7 / Excel PERCENTILE.INC）；
 * 只有 {@code n==0} 降级返回 null，{@code n==1} 走短路但照样给值。
 */
public final class Aggregates {

    private Aggregates() {
    }

    // ------------------------------------------------------------------ 舍入

    /** Python {@code round(double, scale)} 的唯一等价实现。 */
    public static Double round(double value, int scale) {
        if (!Double.isFinite(value)) {
            return value; // NaN / Infinity 原样透出；正常评测口径不会出现
        }
        return new BigDecimal(value).setScale(scale, RoundingMode.HALF_EVEN).doubleValue();
    }

    public static Double round2(double v) {
        return round(v, 2);
    }

    public static Double round3(double v) {
        return round(v, 3);
    }

    public static Double round4(double v) {
        return round(v, 4);
    }

    /** 显式别名，便于守库测试直接按名字调用，不引入包级共用 Rounding 类。 */
    public static Double roundHalfEven(double v, int scale) {
        return round(v, scale);
    }

    // ------------------------------------------------------------ 分位数 / 耗时

    /** 统计块 {@code {"n","mean","p50","p90","p95","max"}}；全字段装箱。 */
    public record LatencyStats(
            Integer n,
            Double mean,
            Double p50,
            Double p90,
            Double p95,
            Double max
    ) {
    }

    /**
     * 线性插值百分位。{@code pos=(n-1)*p}、{@code low=(int)pos}（截断）、
     * {@code high=min(low+1,n-1)}。空样本 null；n==1 短路返回那一个值。
     */
    public static Double percentile(Collection<Double> values, double p) {
        List<Double> vals = values.stream()
                .filter(Objects::nonNull)
                .map(Double::doubleValue)
                .sorted()
                .toList();
        if (vals.isEmpty()) {
            return null;
        }
        if (vals.size() == 1) {
            return round3(vals.get(0));
        }
        double pos = (vals.size() - 1) * p;
        int low = (int) pos;
        int high = Math.min(low + 1, vals.size() - 1);
        double frac = pos - low;
        return round3(vals.get(low) + (vals.get(high) - vals.get(low)) * frac);
    }

    public static LatencyStats latencyStats(Collection<Double> values) {
        List<Double> vals = values == null ? List.of() : values.stream()
                .filter(Objects::nonNull)
                .map(Double::doubleValue)
                .toList();
        if (vals.isEmpty()) {
            return new LatencyStats(0, null, null, null, null, null);
        }
        double sum = 0.0;
        double max = vals.get(0);
        for (double v : vals) {
            sum += v;
            max = Math.max(max, v);
        }
        return new LatencyStats(
                vals.size(),
                round3(sum / vals.size()),
                percentile(vals, 0.50),
                percentile(vals, 0.90),
                percentile(vals, 0.95),
                round3(max)
        );
    }

    // ------------------------------------------------------------------ 行集

    /**
     * 只排除 manual；<b>error 不排除</b>。剔除失败请求会让「超时越多、分数越好看」。
     * 这是行级筛，与 {@link #rate} 的字段级筛是两个维度，不得合并。
     */
    public static List<CaseVerdict> scored(Collection<CaseVerdict> records) {
        if (records == null) {
            return List.of();
        }
        return records.stream()
                .filter(r -> r != null && !"manual".equals(r.expectAction()))
                .toList();
    }

    /**
     * 字段级筛：只数该字段非 null 的行；分母为 0 返回 null（不是 0）。
     */
    public static <T> Double rate(Collection<T> rows, Function<? super T, Boolean> getter) {
        List<Boolean> vals = rows == null ? List.of() : rows.stream()
                .map(getter)
                .filter(Objects::nonNull)
                .toList();
        if (vals.isEmpty()) {
            return null;
        }
        long hits = vals.stream().filter(Boolean::booleanValue).count();
        return round3(hits / (double) vals.size());
    }

    /** 连续值的均值口径：只对「是数值」的行取值；空集 null。 */
    public static <T> Double mean(Collection<T> rows, Function<? super T, ? extends Number> getter) {
        List<Double> vals = new ArrayList<>();
        if (rows != null) {
            for (T row : rows) {
                Number n = getter.apply(row);
                if (n != null) {
                    // getter 的返回类型已是 Number；Java 里 Boolean 不是 Number，
                    // 不存在 Python 的 isinstance(True,(int,float)) 陷阱。
                    vals.add(n.doubleValue());
                }
            }
        }
        if (vals.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        for (double v : vals) {
            sum += v;
        }
        return round4(sum / vals.size());
    }

    // ---------------------------------------------------------- summary_a 装配

    private static final List<String> COVERAGE_NONE_KEYS = List.of(
            "recall_any", "recall_all", "top1_accuracy", "zero_source_on_refuse",
            "zero_source_on_recall", "hit_at_1", "hit_at_3", "hit_at_5", "mrr_at_5",
            "ndcg_at_5", "sources_returned_avg", "sources_distinct_avg", "duplicate_rate",
            "cross_domain_leaks", "forbidden_source_hits", "error_rate"
    );

    /** 组装 cohort A 的完整 28 键摘要；键名用 Python snake_case，便于直接对账。 */
    public static Map<String, Object> summaryA(Collection<CaseVerdict> records) {
        List<CaseVerdict> rows = scored(records);
        List<CaseVerdict> recRows = rows.stream().filter(r -> "recall".equals(r.expectAction())).toList();
        List<CaseVerdict> refRows = rows.stream().filter(r -> "refuse".equals(r.expectAction())).toList();
        List<CaseVerdict> forbidRows = rows.stream().filter(r -> Boolean.TRUE.equals(r.forbidConfigured())).toList();
        List<CaseVerdict> forbidSourceRows = rows.stream()
                .filter(r -> Boolean.TRUE.equals(r.forbidSourcesConfigured())).toList();

        long returned = rows.stream().mapToLong(r -> r.sourcesReturned() == null ? 0 : r.sourcesReturned()).sum();
        long distinct = rows.stream().mapToLong(r -> r.sourcesDistinct() == null ? 0 : r.sourcesDistinct()).sum();
        long nError = rows.stream().filter(r -> r.error() != null).count();

        Map<String, Object> out = new LinkedHashMap<>();
        // ---- retrieval_metrics（22 键）----
        out.put("n_cases", rows.size());
        out.put("n_recall", recRows.size());
        out.put("n_refuse", refRows.size());
        out.put("n_error", (int) nError);
        out.put("error_rate", rows.isEmpty() ? null : round3(nError / (double) rows.size()));
        out.put("recall_any", rate(recRows, CaseVerdict::recallAny));
        out.put("recall_all", rate(recRows, CaseVerdict::recallAll));
        out.put("top1_accuracy", rate(recRows, CaseVerdict::top1Hit));
        out.put("zero_source_on_refuse", rate(refRows, CaseVerdict::zeroSources));
        out.put("zero_source_on_recall", rate(recRows, CaseVerdict::zeroSources));
        out.put("hit_at_1", rate(recRows, CaseVerdict::hitAt1));
        out.put("hit_at_3", rate(recRows, CaseVerdict::hitAt3));
        out.put("hit_at_5", rate(recRows, CaseVerdict::hitAt5));
        out.put("mrr_at_5", mean(recRows, CaseVerdict::mrrAt5));
        out.put("ndcg_at_5", mean(recRows, CaseVerdict::ndcgAt5));
        out.put("sources_returned_avg", rows.isEmpty() ? null : round2(returned / (double) rows.size()));
        out.put("sources_distinct_avg", rows.isEmpty() ? null : round2(distinct / (double) rows.size()));
        out.put("duplicate_rate", returned == 0 ? null : round3((returned - distinct) / (double) returned));
        out.put("cross_domain_leaks", forbidRows.isEmpty() ? null
                : (int) forbidRows.stream().filter(r -> r.polluted() != null && !r.polluted().isEmpty()).count());
        out.put("forbid_coverage", forbidRows.size() + "/" + rows.size());
        out.put("forbidden_source_hits", forbidSourceRows.isEmpty() ? null
                : (int) forbidSourceRows.stream()
                        .filter(r -> r.forbiddenHits() != null && !r.forbiddenHits().isEmpty()).count());
        out.put("forbid_source_coverage", forbidSourceRows.size() + "/" + rows.size());

        String mode = observedMode(rows);
        out.put("answer", answerMetrics(rows, mode));
        out.put("latency", latencyMetrics(records));

        List<CaseVerdict> un = rows.stream().filter(r -> Boolean.FALSE.equals(r.verified())).toList();
        out.put("n_verified", rows.size() - un.size());
        out.put("n_unverified", un.size());
        out.put("unverified_ids", un.stream().map(CaseVerdict::id).toList());
        out.put("zero_coverage_metrics", zeroCoverage(out));
        return out;
    }

    private static String observedMode(List<CaseVerdict> rows) {
        List<String> modes = rows.stream().map(CaseVerdict::mode)
                .filter(Objects::nonNull).distinct().sorted().toList();
        if (modes.size() == 1) {
            return modes.get(0);
        }
        return modes.isEmpty() ? null : "mixed";
    }

    private static Map<String, Object> answerMetrics(List<CaseVerdict> rows, String mode) {
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("refusal_accuracy", null);
        empty.put("refuse_no_marker", null);
        empty.put("over_refusal_rate", null);
        empty.put("citation_precision", null);
        empty.put("cases_with_invalid_citation", null);
        empty.put("field_accuracy", null);
        empty.put("n_field_cases", null);

        List<CaseVerdict> recRows = rows.stream().filter(r -> "recall".equals(r.expectAction())).toList();
        List<CaseVerdict> refRows = rows.stream().filter(r -> "refuse".equals(r.expectAction())).toList();
        List<CaseVerdict> fieldRows = rows.stream()
                .filter(r -> r.fieldHits() != null && !r.fieldHits().isEmpty()).toList();

        List<String> observed = rows.stream().map(CaseVerdict::mode)
                .filter(Objects::nonNull).distinct().sorted().toList();
        boolean applicable = !observed.isEmpty()
                && observed.stream().allMatch(m -> m.equals("deepseek") || m.equals("no-hit"));
        if (!applicable) {
            String seen = String.join("/", observed);
            if (seen.isEmpty()) {
                seen = String.valueOf(mode);
            }
            Map<String, Object> out = new LinkedHashMap<>(empty);
            out.put("applicable", false);
            out.put("reason", "当前观测模式为 " + seen
                    + "：答案由条款原文拼接或未调用 LLM，拒答/引用/字段类指标不反映真实问答能力");
            return reorderAnswer(out);
        }
        if (rows.isEmpty()) {
            Map<String, Object> out = new LinkedHashMap<>(empty);
            out.put("applicable", false);
            out.put("reason", "无有效记录");
            return reorderAnswer(out);
        }

        long totalCited = rows.stream().mapToLong(r -> r.citations() == null ? 0 : r.citations().size()).sum();
        long validCited = rows.stream().mapToLong(r -> (r.citations() == null ? 0 : r.citations().size())
                - (r.invalidCitations() == null ? 0 : r.invalidCitations().size())).sum();
        long fieldTotal = fieldRows.stream().mapToLong(r -> r.fieldHits().size()).sum();
        long fieldHit = fieldRows.stream()
                .mapToLong(r -> r.fieldHits().values().stream().filter(Boolean::booleanValue).count()).sum();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("applicable", true);
        out.put("reason", null);
        out.put("refusal_accuracy", rate(refRows, CaseVerdict::refused));
        out.put("refuse_no_marker", (int) refRows.stream()
                .filter(r -> Boolean.TRUE.equals(r.zeroSources()) && !Boolean.TRUE.equals(r.refused())).count());
        out.put("over_refusal_rate", rate(recRows, CaseVerdict::refused));
        out.put("citation_precision", totalCited == 0 ? null : round3(validCited / (double) totalCited));
        out.put("cases_with_invalid_citation", (int) rows.stream()
                .filter(r -> r.invalidCitations() != null && !r.invalidCitations().isEmpty()).count());
        out.put("field_accuracy", fieldTotal == 0 ? null : round3(fieldHit / (double) fieldTotal));
        out.put("n_field_cases", fieldRows.size());
        return out;
    }

    /** applicable=false 分支按 Python 的 dict 合并顺序摆放键（对账按键名，不按位置）。 */
    private static Map<String, Object> reorderAnswer(Map<String, Object> src) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("applicable", src.get("applicable"));
        out.put("reason", src.get("reason"));
        for (String k : List.of("refusal_accuracy", "refuse_no_marker", "over_refusal_rate",
                "citation_precision", "cases_with_invalid_citation", "field_accuracy", "n_field_cases")) {
            out.put(k, src.get(k));
        }
        return out;
    }

    // ---------------------------------------------------------------- latency

    private record Row(
            String caseId, String cat, String cohort, Integer run, Integer turn,
            String status, Double clientMs, String mode, String retrievalMode,
            String gateReason, Map<String, Object> serverTimings
    ) {
    }

    private static List<Row> attemptRows(Collection<CaseVerdict> records) {
        List<Row> rows = new ArrayList<>();
        if (records == null) {
            return rows;
        }
        for (CaseVerdict rec : records) {
            if (rec.attempts() == null) {
                continue;
            }
            for (CaseVerdict.Attempt a : rec.attempts()) {
                rows.add(new Row(rec.id(), rec.cat(), rec.cohort(), a.run(), a.turn(), a.status(),
                        a.clientMs(), a.mode(), a.retrievalMode(), a.gateReason(), a.serverTimings()));
            }
        }
        return rows;
    }

    private static Map<String, Object> latencyGroup(List<Row> rows) {
        List<Row> success = rows.stream().filter(r -> "success".equals(r.status())).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("n_attempts", rows.size());
        out.put("n_success", success.size());
        out.put("n_timeout", (int) rows.stream().filter(r -> "timeout".equals(r.status())).count());
        out.put("n_error", (int) rows.stream().filter(r -> "error".equals(r.status())).count());
        out.put("client_attempted", latencyStats(rows.stream().map(Row::clientMs).toList()));
        out.put("client_success", latencyStats(success.stream().map(Row::clientMs).toList()));
        out.put("server_chat_success", latencyStats(success.stream().map(r -> num(r.serverTimings(), "chatTotalMs")).toList()));
        out.put("retrieval_success", latencyStats(success.stream()
                .map(r -> num(map(r.serverTimings(), "retrieval"), "totalMs")).toList()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> node, String key) {
        if (node == null || !(node.get(key) instanceof Map<?, ?> m)) {
            return null;
        }
        return (Map<String, Object>) m;
    }

    private static Double num(Map<String, Object> node, String key) {
        if (node == null || !(node.get(key) instanceof Number n) || node.get(key) instanceof Boolean) {
            return null;
        }
        return n.doubleValue();
    }

    private static String gateBucket(String reason) {
        if (reason == null || reason.isEmpty()) {
            return "none";
        }
        if (reason.startsWith("reject:")) {
            return "reject";
        }
        if (reason.startsWith("shadow:")) {
            return "shadow";
        }
        if (reason.equals("off")) {
            return "off";
        }
        if (List.of("no-library", "empty-question", "no-policy", "no-candidate", "no-row").contains(reason)) {
            return "no-gate";
        }
        return "pass";
    }

    private static Map<String, Object> latencyMetrics(Collection<CaseVerdict> records) {
        List<Row> rows = attemptRows(records);
        if (rows.isEmpty()) {
            Map<String, Object> only = new LinkedHashMap<>();
            only.put("n_attempts", 0);
            return only;
        }
        Map<String, Object> out = new LinkedHashMap<>(latencyGroup(rows));
        out.put("by_mode", group(rows, r -> r.mode() == null ? "unknown" : r.mode()));
        out.put("by_gate", group(rows, r -> gateBucket(r.gateReason())));
        out.put("by_rerank", group(rows, r -> r.retrievalMode() != null && r.retrievalMode().contains("rerank")
                ? "rerank" : "no-rerank"));
        out.put("by_category", group(rows, r -> r.cat() == null ? "unknown" : r.cat()));
        out.put("by_turn", group(rows, r -> String.valueOf(r.turn() == null ? 0 : r.turn())));
        return out;
    }

    private static Map<String, Object> group(List<Row> rows, Function<Row, String> keyFn) {
        Map<String, List<Row>> buckets = new TreeMap<>(Comparator.naturalOrder());
        for (Row r : rows) {
            buckets.computeIfAbsent(keyFn.apply(r), k -> new ArrayList<>()).add(r);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        buckets.forEach((k, v) -> out.put(k, latencyGroup(v)));
        return out;
    }

    // ------------------------------------------------------- zero_coverage

    /** null ≠ 0：分母为 0 / 覆盖率 0 的指标集中点名，顺序敏感。 */
    public static List<String> zeroCoverage(Map<String, Object> block) {
        List<String> out = new ArrayList<>();
        for (String k : COVERAGE_NONE_KEYS) {
            if (block.get(k) == null) {
                out.add(k);
            }
        }
        for (String k : List.of("forbid_coverage", "forbid_source_coverage")) {
            String v = String.valueOf(block.get(k));
            int slash = v.indexOf('/');
            if (slash < 0) {
                continue;
            }
            String num = v.substring(0, slash);
            String den = v.substring(slash + 1);
            if (den.isEmpty() || den.equals("0") || num.equals("0")) {
                out.add(k + "=" + v);
            }
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> answer = (Map<String, Object>) block.get("answer");
        if (answer != null && Boolean.TRUE.equals(answer.get("applicable"))) {
            for (String k : List.of("refusal_accuracy", "over_refusal_rate", "citation_precision",
                    "field_accuracy", "refuse_no_marker")) {
                if (answer.get(k) == null) {
                    out.add("answer." + k);
                }
            }
        }
        return out;
    }
}
