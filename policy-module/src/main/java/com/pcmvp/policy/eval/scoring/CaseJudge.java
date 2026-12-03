package com.pcmvp.policy.eval.scoring;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code docs/eval/run_eval.py::judge_case} 的纯函数移植。
 *
 * <p><b>无状态、无注入、无 IO</b>：不是 {@code @Component}，不读文件/时钟/网络。
 * 唯一入口 {@link #judge(ScoringInput)}；live 与回放必须共用它。
 *
 * <p><b>阶段顺序不可调换</b>：
 * <ol>
 *   <li>{@code polluted} 必须在三个分支之后算（要看分支已把 {@code zeroSources} 等覆写成什么，且对 error/manual/refuse 全部生效）；</li>
 *   <li>{@code failureSecondary} 必须在 precondition 覆写之后算（{@code not_verified} 不再命中 partial_recall 判据）。</li>
 * </ol>
 * 顺序错了不报错，只会让「前置未满足」的题被算成「零召回不通过」或被挂上假副标签。
 *
 * <p><b>error 是自由文本快照</b>：如 {@code TimeoutError: <urlopen error timed out>}。
 * 这里唯一的语义是 {@code error != null} ⇒ 该 attempt 失败；不建枚举、不匹配字符串、不 trim、不截断。
 */
public final class CaseJudge {

    private CaseJudge() {
    }

    private static final Pattern CLAUSE_RE = Pattern.compile("第[一二三四五六七八九十百零〇\\d]+条");

    private static final List<String> REFUSAL_MARKERS = List.of(
            "未检索到", "没有检索到", "未找到", "没有相关", "不涉及", "未涉及",
            "无法确定", "无法回答", "不属于", "请换一个问法", "请咨询");

    private static final int K_RANK = 5;

    /** 不用 Math.log2：本仓 ECJ 在 --release 21 下仍报 log2(int) undefined，log/log 在所有 JDK 上一致。 */
    private static final double LN2 = Math.log(2.0);

    private static double log2(double x) {
        return Math.log(x) / LN2;
    }

    /** 唯一入口。 */
    public static CaseVerdict judge(ScoringInput in) {
        ScoringInput.GoldenCase c = in.caseSpec();
        List<ScoringInput.Observation> runs = in.runs() == null ? List.of() : in.runs();
        List<ScoringInput.Observation> ok = runs.stream()
                .filter(r -> r != null && r.error() == null)
                .toList();
        ScoringInput.Observation primary = in.primary() != null ? in.primary()
                : (ok.isEmpty() ? (runs.isEmpty() ? null : runs.get(runs.size() - 1)) : ok.get(ok.size() - 1));
        if (primary == null) {
            throw new IllegalArgumentException("judge: primary 与 runs 均为空");
        }

        List<ScoringInput.Source> sources = primary.sources() == null ? List.of() : primary.sources();
        String answer = primary.answer() == null ? "" : primary.answer();
        Set<SourceKey> distinct = new LinkedHashSet<>();
        for (ScoringInput.Source s : sources) {
            distinct.add(new SourceKey(str(s.policy()), str(s.clauseNo()), str(s.content())));
        }
        String top1 = sources.isEmpty() ? null : sources.get(0).clauseNo();

        Draft d = new Draft();
        d.id = c.id();
        d.cat = c.cat();
        d.q = c.q();
        d.expectAction = c.expectAction();
        d.difficulty = c.difficulty();
        d.variant = c.variant();
        d.clauseKey = c.clauseKey();
        d.tags = c.tags() == null ? List.of() : c.tags();
        d.split = c.split() == null || c.split().isEmpty() ? "dev" : c.split();
        d.postFix = Boolean.TRUE.equals(c.postFix());
        d.cohort = Boolean.TRUE.equals(c.postFix()) ? "B" : "A";
        d.gapReason = c.gapReason();
        d.forbidConfigured = c.forbidPolicyContains() != null && !c.forbidPolicyContains().isEmpty();
        d.forbidSourcesConfigured = c.forbidSources() != null && !c.forbidSources().isEmpty();
        d.error = primary.error();
        d.mode = primary.mode();
        d.retrievalMode = primary.retrievalMode();
        d.gateReason = primary.gateReason();
        d.sources = sources;
        d.answer = primary.answer();
        d.timings = primary.timings() == null ? Map.of() : primary.timings();
        d.clientMs = primary.clientMs();
        d.attempts = attemptsOf(runs);
        d.sourcesReturned = sources.size();
        d.sourcesDistinct = distinct.size();
        d.duplicateCount = sources.size() - distinct.size();
        d.top1 = top1;
        d.zeroSources = sources.isEmpty();
        // 可判定字段初始为 null，绝不用 false / 0 预填。
        d.verified = true;
        d.missingGroups = new ArrayList<>();
        d.polluted = new ArrayList<>();
        d.forbiddenHits = new ArrayList<>();
        d.failureSecondary = new ArrayList<>();
        d.citations = new ArrayList<>();
        d.invalidCitations = new ArrayList<>();
        d.fieldHits = new LinkedHashMap<>();

        // ---- 阶段 4：三分支（互斥）----
        if (primary.error() != null) {
            d.failureReason = "request_error";
            // 测不了不等于通过：请求失败的题留在分母里，且所有「通过即得分」字段显式 false/0。
            d.refused = false;
            d.recallAny = false;
            d.recallAll = false;
            d.top1Hit = false;
            d.hitAt1 = false;
            d.hitAt3 = false;
            d.hitAt5 = false;
            d.zeroSources = false;
            d.mrrAt5 = 0.0;
            d.ndcgAt5 = 0.0;
        } else if ("manual".equals(c.expectAction())) {
            d.failureReason = "manual";
            // manual 分支不判拒答：refused 保持 null（装箱铁律的活样本）。
        } else {
            // 所有题都判一次「答案是否明确拒答」，供 over_refusal_rate 使用。
            d.refused = isRefusal(answer, sources);
        }

        // ---- 阶段 5：failure_reason 互斥链 ----
        if (d.failureReason == null) {
            if ("refuse".equals(c.expectAction())) {
                if (!sources.isEmpty()) {
                    d.failureReason = "sources_present";
                } else if (!Boolean.TRUE.equals(d.refused)) {
                    d.failureReason = "no_refusal_marker";
                } else {
                    d.failureReason = "pass";
                }
            } else {
                List<ScoringInput.Expect> groups = c.expectSources() == null ? List.of() : c.expectSources();
                List<Boolean> hits = new ArrayList<>();
                for (ScoringInput.Expect g : groups) {
                    hits.add(groupSatisfied(sources, g));
                }
                for (int i = 0; i < hits.size(); i++) {
                    if (!hits.get(i)) {
                        d.missingGroups.add(i);
                    }
                }
                // recallAll / recallAny 在单组题上恒等：这是设计而非巧合，禁止合并或短路。
                d.recallAll = hits.isEmpty() ? null : hits.stream().allMatch(Boolean::booleanValue);
                d.recallAny = hits.isEmpty() ? null : hits.stream().anyMatch(Boolean::booleanValue);
                d.top1Hit = !sources.isEmpty() && !groups.isEmpty() && groups.stream()
                        .flatMap(g -> candidates(g).stream())
                        .anyMatch(x -> sourceMatches(sources.get(0), x));
                Rank r = rankMetrics(sources, groups);
                d.hitAt1 = r.hit1;
                d.hitAt3 = r.hit3;
                d.hitAt5 = r.hit5;
                d.mrrAt5 = r.mrr;
                d.ndcgAt5 = r.ndcg;

                if (sources.isEmpty()) {
                    d.failureReason = "no_sources";
                } else if (!Boolean.TRUE.equals(d.recallAny)) {
                    d.failureReason = "not_in_top5";
                } else if (!Boolean.TRUE.equals(d.recallAll)) {
                    d.failureReason = "partial_recall";
                } else if (!Boolean.TRUE.equals(d.top1Hit)) {
                    d.failureReason = "top1_wrong";
                } else {
                    d.failureReason = "pass";
                }
            }
        }

        // ---- 阶段 6：precondition 覆写（必须在 5 之后，要留 observedFailureReason）----
        Map<String, Object> pre = c.precondition();
        if (pre != null && !pre.isEmpty() && !Boolean.TRUE.equals(pre.get("satisfied"))) {
            d.verified = false;
            Object desc = pre.get("desc");
            d.unverifiedReason = desc instanceof String s && !s.isEmpty() ? s : "前置条件未满足";
            d.observedFailureReason = d.failureReason;
            d.failureReason = "not_verified";
            d.recallAny = false;
            d.recallAll = false;
            d.top1Hit = false;
            d.refused = false;
            d.zeroSources = false;
            d.hitAt1 = false;
            d.hitAt3 = false;
            d.hitAt5 = false;
            d.mrrAt5 = 0.0;
            d.ndcgAt5 = 0.0;
        }

        // ---- 阶段 7：polluted（必须在三分支之后；对所有题生效）----
        for (ScoringInput.Source s : sources) {
            String policy = str(s.policy());
            boolean leak = c.forbidPolicyContains() != null && c.forbidPolicyContains().stream()
                    .filter(Objects::nonNull)
                    .anyMatch(p -> policy.contains(p));
            if (leak) {
                d.polluted.add(truncate30(policy));
            }
        }

        // ---- 阶段 8：failureSecondary（必须在 precondition 覆写之后）----
        if ("partial_recall".equals(d.failureReason) && Boolean.FALSE.equals(d.top1Hit)) {
            d.failureSecondary.add("top1_wrong");
        }

        // ---- 阶段 9：forbiddenHits（精确匹配，与 polluted 不是同一条规则）----
        List<ScoringInput.Expect> forbids = new ArrayList<>();
        if (c.forbidSources() != null) {
            for (ScoringInput.Expect item : c.forbidSources()) {
                forbids.addAll(candidates(item));
            }
        }
        if (!forbids.isEmpty()) {
            for (ScoringInput.Source s : sources) {
                if (forbids.stream().anyMatch(f -> sourceMatches(s, f))) {
                    d.forbiddenHits.add(str(s.policy()) + "·" + str(s.clauseNo()));
                }
            }
        }

        // ---- 阶段 10：citations / invalidCitations（读 answer 全文）----
        Matcher matcher = CLAUSE_RE.matcher(answer);
        while (matcher.find()) {
            d.citations.add(matcher.group());
        }
        Set<String> present = new LinkedHashSet<>();
        for (ScoringInput.Source s : sources) {
            if (s.clauseNo() != null) {
                present.add(s.clauseNo());
            }
        }
        for (String cited : d.citations) {
            if (!present.contains(cited)) {
                d.invalidCitations.add(cited);
            }
        }

        // ---- 阶段 11：fieldHits ----
        if (c.expectFields() != null) {
            for (Map.Entry<String, Object> e : c.expectFields().entrySet()) {
                Object v = e.getValue();
                List<?> accepts = v instanceof List<?> l ? l : List.of(v);
                boolean hit = accepts.stream()
                        .filter(Objects::nonNull)
                        .anyMatch(x -> answer.contains(String.valueOf(x)));
                d.fieldHits.put(e.getKey(), hit);
            }
        }

        // ---- 阶段 12：repeat（用全部 runs，含 error）----
        d.repeatRuns = runs.size();
        d.repeatErrors = runs.size() - ok.size();
        Set<String> top1Values = new TreeSet<>(ComparatorForNullableString.INSTANCE);
        for (ScoringInput.Observation r : ok) {
            String v = r.sources() == null || r.sources().isEmpty() ? null : r.sources().get(0).clauseNo();
            top1Values.add(v);
        }
        d.top1Values = new ArrayList<>(top1Values);
        d.top1Stable = ok.isEmpty() ? null : top1Values.size() <= 1;
        List<Double> clientMsValues = new ArrayList<>();
        for (ScoringInput.Observation r : runs) {
            clientMsValues.add(r == null ? null : r.clientMs());
        }
        d.clientMsValues = clientMsValues;
        d.clientMsStats = Aggregates.latencyStats(clientMsValues);

        return d.toVerdict();
    }

    // ---------------------------------------------------------------- 子过程

    private record SourceKey(String policy, String clauseNo, String content) {
    }

    private record Rank(Boolean hit1, Boolean hit3, Boolean hit5, Double mrr, Double ndcg) {
    }

    private static String str(String s) {
        return s == null ? "" : s;
    }

    /** Python 切片 {@code policy[:30]} 按 code point，不是 UTF-16 code unit。 */
    private static String truncate30(String s) {
        if (s.codePointCount(0, s.length()) <= 30) {
            return s;
        }
        return s.substring(0, s.offsetByCodePoints(0, 30));
    }

    /** policy 子串包含 + clauseNo 精确相等。把 clauseNo 写成 contains 会让「第1条」命中「第14条」。 */
    private static boolean sourceMatches(ScoringInput.Source s, ScoringInput.Expect e) {
        return str(s.policy()).contains(e.policyContains()) && Objects.equals(s.clauseNo(), e.clauseNo());
    }

    /** 自身 + alt；漏掉 alt 会让 recall 系统性低估（假红）。 */
    private static List<ScoringInput.Expect> candidates(ScoringInput.Expect item) {
        List<ScoringInput.Expect> out = new ArrayList<>();
        out.add(item);
        if (item.alt() != null) {
            out.addAll(item.alt());
        }
        return out;
    }

    private static boolean groupSatisfied(List<ScoringInput.Source> sources, ScoringInput.Expect g) {
        List<ScoringInput.Expect> cs = candidates(g);
        for (ScoringInput.Source s : sources) {
            for (ScoringInput.Expect c : cs) {
                if (sourceMatches(s, c)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 有依据 ⇒ 不可能是拒答；否则 answer.strip() 命中 11 个标记之一。 */
    private static boolean isRefusal(String answer, List<ScoringInput.Source> sources) {
        if (!sources.isEmpty()) {
            return false;
        }
        String a = answer == null ? "" : answer.strip();
        return REFUSAL_MARKERS.stream().anyMatch(a::contains);
    }

    /**
     * hit@k / MRR@5 / nDCG@5；只按 golden 必中组算，相关度二值。
     * MRR 用 {@code 1/min(firstRank)}（不是均值）；nDCG 的 IDCG 按组数截到 5。
     */
    private static Rank rankMetrics(List<ScoringInput.Source> sources, List<ScoringInput.Expect> groups) {
        if (groups.isEmpty()) {
            return new Rank(null, null, null, null, null);
        }
        List<Integer> firstRanks = new ArrayList<>();
        for (ScoringInput.Expect g : groups) {
            Integer first = null;
            List<ScoringInput.Expect> cs = candidates(g);
            for (int i = 0; i < sources.size(); i++) {
                boolean matched = false;
                for (ScoringInput.Expect c : cs) {
                    if (sourceMatches(sources.get(i), c)) {
                        matched = true;
                        break;
                    }
                }
                if (matched) {
                    first = i + 1; // 1-based
                    break;
                }
            }
            firstRanks.add(first);
        }

        // hit(k)：只看是否有任一组的首次命中位次 <= k。
        java.util.function.IntPredicate hitAt = k -> firstRanks.stream()
                .anyMatch(r -> r != null && r <= k);

        List<Integer> inTopK = firstRanks.stream().filter(r -> r != null && r <= K_RANK).toList();
        double mrr = inTopK.isEmpty() ? 0.0 : 1.0 / inTopK.stream().mapToInt(Integer::intValue).min().orElseThrow();

        double dcg = 0.0;
        List<Integer> pending = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            pending.add(i);
        }
        int limit = Math.min(sources.size(), K_RANK);
        for (int idx = 1; idx <= limit; idx++) {
            ScoringInput.Source s = sources.get(idx - 1);
            for (int j = 0; j < pending.size(); j++) {
                int gi = pending.get(j);
                boolean matched = false;
                for (ScoringInput.Expect c : candidates(groups.get(gi))) {
                    if (sourceMatches(s, c)) {
                        matched = true;
                        break;
                    }
                }
                if (matched) {
                    dcg += 1.0 / log2(idx + 1);
                    pending.remove(j); // 每组最多贡献一次，一条 source 最多计一个组
                    break;
                }
            }
        }
        double idcg = 0.0;
        for (int i = 1; i <= Math.min(groups.size(), K_RANK); i++) {
            idcg += 1.0 / log2(i + 1);
        }
        return new Rank(
                hitAt.test(1),
                hitAt.test(3),
                hitAt.test(5),
                Aggregates.round4(mrr),
                idcg == 0.0 ? null : Aggregates.round4(dcg / idcg)
        );
    }

    private static List<CaseVerdict.Attempt> attemptsOf(List<ScoringInput.Observation> runs) {
        List<CaseVerdict.Attempt> out = new ArrayList<>();
        for (int ri = 0; ri < runs.size(); ri++) {
            ScoringInput.Observation run = runs.get(ri);
            if (run == null) {
                continue;
            }
            List<ScoringInput.Turn> turns = run.turns() == null ? List.of() : run.turns();
            for (int ti = 0; ti < turns.size(); ti++) {
                ScoringInput.Turn t = turns.get(ti);
                out.add(new CaseVerdict.Attempt(
                        ri + 1, ti + 1, t.question(), t.status(), t.clientMs(), t.mode(),
                        t.retrievalMode(), t.gateReason(), t.serverTimings(),
                        "success".equals(t.status()) ? null : run.error()));
            }
        }
        return out;
    }

    /** Python {@code sorted(..., key=lambda x: str(x))}：null 的 key 是 "None"。 */
    private enum ComparatorForNullableString implements java.util.Comparator<String> {
        INSTANCE;

        @Override
        public int compare(String a, String b) {
            return (a == null ? "None" : a).compareTo(b == null ? "None" : b);
        }
    }

    /** 可变草稿：记录不可变，但判分过程要按顺序反复覆写，故先攒再一次性构造。 */
    private static final class Draft {
        String id, cat, q, expectAction, difficulty, variant, clauseKey, split;
        List<String> tags;
        Boolean postFix;
        String cohort, gapReason;
        Boolean forbidConfigured, forbidSourcesConfigured;
        String error, mode, retrievalMode, gateReason;
        List<ScoringInput.Source> sources;
        String answer;
        Map<String, Object> timings;
        Double clientMs;
        List<CaseVerdict.Attempt> attempts;
        Integer sourcesReturned, sourcesDistinct, duplicateCount;
        String top1;
        Boolean zeroSources, verified;
        String unverifiedReason, observedFailureReason;
        Boolean refused, recallAny, recallAll, top1Hit, hitAt1, hitAt3, hitAt5;
        Double mrrAt5, ndcgAt5;
        List<Integer> missingGroups;
        List<String> polluted, forbiddenHits, failureSecondary, citations, invalidCitations;
        String failureReason;
        Map<String, Boolean> fieldHits;
        Integer repeatRuns, repeatErrors;
        List<String> top1Values;
        Boolean top1Stable;
        List<Double> clientMsValues;
        Aggregates.LatencyStats clientMsStats;

        CaseVerdict toVerdict() {
            return new CaseVerdict(
                    id, cat, q, expectAction, difficulty, variant, clauseKey, tags, split,
                    postFix, cohort, gapReason, forbidConfigured, forbidSourcesConfigured,
                    error, mode, retrievalMode, gateReason,
                    sources, answer, timings, clientMs, attempts,
                    sourcesReturned, sourcesDistinct, duplicateCount, top1, zeroSources,
                    verified, unverifiedReason, observedFailureReason,
                    refused, recallAny, recallAll, top1Hit, hitAt1, hitAt3, hitAt5, mrrAt5, ndcgAt5,
                    missingGroups, polluted, forbiddenHits, failureReason, failureSecondary,
                    citations, invalidCitations, fieldHits,
                    new CaseVerdict.Repeat(repeatRuns, repeatErrors, top1Values, top1Stable,
                            clientMsValues, clientMsStats)
            );
        }
    }
}
