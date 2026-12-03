package com.pcmvp.policy.eval.scoring;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 把 {@code run_eval.py::judge_case} 的三份黄金期望值逐字段搬进 Java 单测。
 *
 * <p><b>expected 是 oracle，不反向回填。</b>比较规则照抄
 * {@code docs/eval/fixtures/expected/README.md} 第 2 节：expected 里出现的键必须逐键相等；
 * {@code null} 与 {@code false}/{@code 0} 严格区分；数值容差 1e-9；列表顺序敏感。
 *
 * <p>契约豁免键（{@code _excluded} / {@code _excluded_shape_rule}）：
 * {@code records[].clientMs/timings/attempts/sources/answer}、{@code repeat.client_ms_values}，
 * 以及 latency 统计块里的 mean/p50/p90/p95/max（只比 n）。
 */
class CaseJudgeParityTest {

    private static final ObjectMapper M = new ObjectMapper();
    private static final double TOL = 1e-9;

    /** 15 个判定字段：必须真的出现在 expected 里，否则「subset 全绿」只是没测。 */
    private static final List<String> MUST_HAVE_RECORD_KEYS = List.of(
            "sources_returned", "sources_distinct", "duplicate_count", "top1",
            "recall_any", "recall_all", "top1_hit", "zero_sources",
            "forbidden_hits", "polluted", "refused", "verified",
            "failure_reason", "invalid_citations", "field_hits");

    private static final Map<String, Function<CaseVerdict, Object>> RECORD_FIELDS = new LinkedHashMap<>();

    static {
        RECORD_FIELDS.put("id", CaseVerdict::id);
        RECORD_FIELDS.put("cat", CaseVerdict::cat);
        RECORD_FIELDS.put("q", CaseVerdict::q);
        RECORD_FIELDS.put("expect_action", CaseVerdict::expectAction);
        RECORD_FIELDS.put("difficulty", CaseVerdict::difficulty);
        RECORD_FIELDS.put("variant", CaseVerdict::variant);
        RECORD_FIELDS.put("clause_key", CaseVerdict::clauseKey);
        RECORD_FIELDS.put("tags", CaseVerdict::tags);
        RECORD_FIELDS.put("split", CaseVerdict::split);
        RECORD_FIELDS.put("post_fix", CaseVerdict::postFix);
        RECORD_FIELDS.put("cohort", CaseVerdict::cohort);
        RECORD_FIELDS.put("gap_reason", CaseVerdict::gapReason);
        RECORD_FIELDS.put("forbid_configured", CaseVerdict::forbidConfigured);
        RECORD_FIELDS.put("forbid_sources_configured", CaseVerdict::forbidSourcesConfigured);
        RECORD_FIELDS.put("error", CaseVerdict::error);
        RECORD_FIELDS.put("mode", CaseVerdict::mode);
        RECORD_FIELDS.put("sources_returned", CaseVerdict::sourcesReturned);
        RECORD_FIELDS.put("sources_distinct", CaseVerdict::sourcesDistinct);
        RECORD_FIELDS.put("duplicate_count", CaseVerdict::duplicateCount);
        RECORD_FIELDS.put("top1", CaseVerdict::top1);
        RECORD_FIELDS.put("zero_sources", CaseVerdict::zeroSources);
        RECORD_FIELDS.put("retrievalMode", CaseVerdict::retrievalMode);
        RECORD_FIELDS.put("gateReason", CaseVerdict::gateReason);
        RECORD_FIELDS.put("verified", CaseVerdict::verified);
        RECORD_FIELDS.put("unverified_reason", CaseVerdict::unverifiedReason);
        RECORD_FIELDS.put("observed_failure_reason", CaseVerdict::observedFailureReason);
        RECORD_FIELDS.put("refused", CaseVerdict::refused);
        RECORD_FIELDS.put("recall_any", CaseVerdict::recallAny);
        RECORD_FIELDS.put("recall_all", CaseVerdict::recallAll);
        RECORD_FIELDS.put("top1_hit", CaseVerdict::top1Hit);
        RECORD_FIELDS.put("hit_at_1", CaseVerdict::hitAt1);
        RECORD_FIELDS.put("hit_at_3", CaseVerdict::hitAt3);
        RECORD_FIELDS.put("hit_at_5", CaseVerdict::hitAt5);
        RECORD_FIELDS.put("mrr_at_5", CaseVerdict::mrrAt5);
        RECORD_FIELDS.put("ndcg_at_5", CaseVerdict::ndcgAt5);
        RECORD_FIELDS.put("missing_groups", CaseVerdict::missingGroups);
        RECORD_FIELDS.put("polluted", CaseVerdict::polluted);
        RECORD_FIELDS.put("forbidden_hits", CaseVerdict::forbiddenHits);
        RECORD_FIELDS.put("failure_reason", CaseVerdict::failureReason);
        RECORD_FIELDS.put("failure_secondary", CaseVerdict::failureSecondary);
        RECORD_FIELDS.put("citations", CaseVerdict::citations);
        RECORD_FIELDS.put("invalid_citations", CaseVerdict::invalidCitations);
        RECORD_FIELDS.put("field_hits", CaseVerdict::fieldHits);
        RECORD_FIELDS.put("repeat", CaseJudgeParityTest::repeatMap);
    }

    private static Path repo;
    private static Map<String, ScoringInput.GoldenCase> golden;

    @BeforeAll
    static void locateInputs() throws Exception {
        Path p = Path.of("").toAbsolutePath();
        for (int i = 0; i < 8; i++) {
            if (Files.isDirectory(p.resolve("docs/eval/fixtures/expected"))) {
                repo = p;
                break;
            }
            p = p.getParent();
            if (p == null) {
                break;
            }
        }
        if (repo == null) {
            fail("找不到仓库根（需要 docs/eval/fixtures/expected），当前 user.dir="
                    + System.getProperty("user.dir"));
        }
        JsonNode g = M.readTree(fixture("../golden-set-v3.json").toFile());
        golden = new LinkedHashMap<>();
        for (JsonNode c : g.get("cases")) {
            golden.put(c.get("id").asText(), golden(c));
        }
    }

    // ------------------------------------------------------------------ 三组 fixture

    @Test
    void edgeCasesParity() throws Exception {
        runFixture("edge-cases");
    }

    @Test
    void sampleCasesParity() throws Exception {
        runFixture("sample-cases-3");
    }

    @Test
    void emptyCoverageParity() throws Exception {
        runFixture("empty-coverage-cases");
    }

    @Test
    void syntheticBranchesParity() throws Exception {
        JsonNode exp = readExpected("edge-cases");
        JsonNode syn = exp.get("synthetic");
        assertTrue(syn != null && syn.size() == 2, "edge-cases expected 应带 2 条合成分支");
        List<String> errs = new ArrayList<>();
        for (JsonNode s : syn) {
            ScoringInput.GoldenCase c = golden(s.get("case"));
            ScoringInput.Observation obs = observation(s.get("observation"));
            CaseVerdict got = CaseJudge.judge(new ScoringInput(c, obs, List.of(obs)));
            subset(s.get("expected"), M.valueToTree(recordMap(got)), "synthetic:" + s.get("_branch").asText(), errs);
        }
        report(errs, "synthetic");
    }

    /**
     * 显式点名 serverTimings 的覆盖状态，不让 {@code 0==0} 把「没测到」蒙过去。
     *
     * <p>README §9 记录的历史空洞是「fixture 只在 run 层写 timings，turn 层没有 serverTimings」。
     * 当前三份 fixture 的 turn 已经补上，expected 里 server_chat_success.n / retrieval_success.n
     * 都是正数；若哪天它们退回 0（空洞重现），本用例会直接红，而不是继续绿着骗人。
     */
    @Test
    void serverTimingsCoverageIsExplicitlyVisible() throws Exception {
        for (String name : List.of("edge-cases", "sample-cases-3", "empty-coverage-cases")) {
            JsonNode exp = readExpected(name);
            JsonNode lat = exp.get("summary_a").get("latency");
            int expectedChatN = lat.get("server_chat_success").get("n").asInt();
            int expectedRetrievalN = lat.get("retrieval_success").get("n").asInt();
            assertTrue(expectedChatN > 0, name + ": server_chat_success.n 退化为 0，turn 级覆盖空洞重现");
            assertTrue(expectedRetrievalN > 0, name + ": retrieval_success.n 退化为 0，turn 级覆盖空洞重现");

            List<CaseVerdict> verdicts = runFixtureQuiet(name);
            Map<String, Object> summary = Aggregates.summaryA(verdicts);
            @SuppressWarnings("unchecked")
            Map<String, Object> gotLat = (Map<String, Object>) summary.get("latency");
            assertEquals(expectedChatN, nOf(gotLat, "server_chat_success"), name + ": chat n");
            assertEquals(expectedRetrievalN, nOf(gotLat, "retrieval_success"), name + ": retrieval n");
        }
    }

    /**
     * 手算口径（不来自 Java 输出）：{@code _rate} 只数字段可判定的行。
     * 三行里一个 null ⇒ 分母 2、命中 1 ⇒ 0.5；把 null 算进分母会得到 0.333。
     * shipped fixture 的 rate 调用恰好没有「行集内含 null」的样本，这条把该口径显式钉住。
     */
    @Test
    void rateSkipsUndecidableRows() {
        List<Boolean> rows = Arrays.asList(true, null, false);
        assertEquals(0.5, Aggregates.rate(rows, x -> x), 0.0);
        assertEquals(null, Aggregates.rate(List.<Boolean>of(), x -> x));
    }

    /**
     * 手算口径（不来自 Java 输出）：before=partial_recall + top1 错，precondition 覆写后
     * 主因变 {@code not_verified}，副标签必须为空——未验证题不能被挂 {@code top1_wrong}。
     * shipped 的 precondition 合成题 before 是 pass，挪顺序看不出差别，这条补上那个缺口。
     */
    @Test
    void preconditionOverwriteSuppressesSecondaryFailure() {
        ScoringInput.GoldenCase c = new ScoringInput.GoldenCase(
                "__PRE_SEC__", "matrix", "合成", "recall",
                List.of(new ScoringInput.Expect("资产处置监督管理办法", "第8条", null),
                        new ScoringInput.Expect("资产处置监督管理办法", "第14条", null)),
                null, List.of(), "dev", Map.of(), List.of(), List.of(), false, null, null, null,
                Map.of("satisfied", false, "desc", "语料未重建"));
        ScoringInput.Observation obs = new ScoringInput.Observation(
                List.of(new ScoringInput.Source("资产处置监督管理办法", "第9条", "甲"),
                        new ScoringInput.Source("资产处置监督管理办法", "第8条", "乙")),
                "依据第9条。", "deepseek", "hybrid+rerank", "pass", Map.of(), 10.0, List.of(), null);
        CaseVerdict v = CaseJudge.judge(new ScoringInput(c, obs, List.of(obs)));
        assertEquals("partial_recall", v.observedFailureReason());
        assertEquals("not_verified", v.failureReason());
        assertFalse(v.top1Hit());
        assertEquals(List.of(), v.failureSecondary());
    }

    /** 半-even 六值表：舍入实现放在 Aggregates，这里按表逐个锁死。 */
    @Test
    void roundingMatchesPythonHalfEvenSixValues() {
        assertEquals(0.1231, Aggregates.round(0.12315, 4), 0.0);
        assertEquals(0.1232, Aggregates.round(0.12325, 4), 0.0);
        assertEquals(0.1231, Aggregates.round(0.12305, 4), 0.0);
        assertEquals(0.0003, Aggregates.round(2.5e-4, 4), 0.0);
        assertEquals(2.67, Aggregates.round(2.675, 2), 0.0);
        assertEquals(2.0, Aggregates.round(2.5, 0), 0.0);
    }

    // ------------------------------------------------------------------ 装配 / 比较

    private static void runFixture(String name) throws Exception {
        List<String> errs = new ArrayList<>();
        List<CaseVerdict> verdicts = runFixtureQuiet(name, errs);
        JsonNode exp = readExpected(name);
        for (String k : MUST_HAVE_RECORD_KEYS) {
            for (JsonNode r : exp.get("records")) {
                assertTrue(r.has(k), name + ": expected records[" + r.get("id").asText()
                        + "] 缺契约字段 " + k + "（缺键 = 永不被验证）");
                assertTrue(RECORD_FIELDS.containsKey(k), name + ": 字段抽取表缺 " + k);
            }
        }
        JsonNode expSummary = exp.get("summary_a");
        assertEquals(28, expSummary.size(), name + ": summary_a 契约应为 28 键，实测 " + expSummary.size());
        subset(expSummary, M.valueToTree(Aggregates.summaryA(verdicts)), "summary_a", errs);
        report(errs, name);
    }

    /** 只判分、不比较，供 serverTimings 覆盖用例复用。 */
    private static List<CaseVerdict> runFixtureQuiet(String name) throws Exception {
        return runFixtureQuiet(name, new ArrayList<>());
    }

    private static List<CaseVerdict> runFixtureQuiet(String name, List<String> ignored) throws Exception {
        Path casesPath = fixture(name + ".json");
        JsonNode cases = M.readTree(casesPath.toFile());
        JsonNode exp = readExpected(name);
        assertEquals(exp.get("_golden_sha256").asText(), sha16(fixture("../golden-set-v3.json")),
                name + ": golden 已变更，expected 过期（必须重跑 gen_expected.py）");
        assertEquals(exp.get("_cases_sha256").asText(), sha16(casesPath),
                name + ": fixture 已变更，expected 过期（必须重跑 gen_expected.py）");

        List<CaseVerdict> verdicts = new ArrayList<>();
        Map<String, JsonNode> expectedById = new LinkedHashMap<>();
        for (JsonNode r : exp.get("records")) {
            expectedById.put(r.get("id").asText(), r);
        }
        for (JsonNode item : cases.get("cases")) {
            String id = item.get("id").asText();
            ScoringInput.GoldenCase c = golden.get(id);
            assertTrue(c != null, name + ": golden 缺用例 " + id);
            List<ScoringInput.Observation> runs = new ArrayList<>();
            for (JsonNode r : item.get("runs")) {
                runs.add(observation(r));
            }
            ScoringInput.Observation primary = runs.stream()
                    .filter(r -> r.error() == null)
                    .reduce((a, b) -> b).orElse(runs.get(runs.size() - 1));
            CaseVerdict got = CaseJudge.judge(new ScoringInput(c, primary, runs));
            verdicts.add(got);
            JsonNode want = expectedById.get(id);
            assertTrue(want != null, name + ": expected 缺用例 " + id);
            subset(want, M.valueToTree(recordMap(got)), "records[" + id + "]", ignored);
        }
        assertEquals(exp.get("_case_count").asInt(), verdicts.size(), name + ": 判分题数");
        return verdicts;
    }

    private static Map<String, Object> recordMap(CaseVerdict v) {
        Map<String, Object> out = new LinkedHashMap<>();
        RECORD_FIELDS.forEach((k, f) -> out.put(k, f.apply(v)));
        return out;
    }

    /** repeat 只比 expected 里有的键：client_ms_values 是契约豁免，client_ms 只比 n。 */
    private static Map<String, Object> repeatMap(CaseVerdict v) {
        CaseVerdict.Repeat r = v.repeat();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runs", r.runs());
        out.put("errors", r.errors());
        out.put("top1_values", r.top1Values());
        out.put("top1_stable", r.top1Stable());
        out.put("client_ms", Map.of("n", r.clientMs() == null ? null : r.clientMs().n()));
        return out;
    }

    private static int nOf(Map<String, Object> latency, String key) {
        Object block = latency.get(key);
        if (block instanceof Aggregates.LatencyStats s) {
            return s.n();
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) block;
        return ((Number) m.get("n")).intValue();
    }

    /** 契约：只比 expected 出现的键；null/bool/数值/字符串/列表严格区分。 */
    private static void subset(JsonNode want, JsonNode got, String path, List<String> errs) {
        if (want == null || want.isNull()) {
            if (got != null && !got.isNull()) {
                errs.add(path + ": expected null, got " + got);
            }
            return;
        }
        if (got == null || got.isNull()) {
            errs.add(path + ": expected " + want + ", got null");
            return;
        }
        if (want.isObject()) {
            if (!got.isObject()) {
                errs.add(path + ": expected object, got " + got.getNodeType());
                return;
            }
            want.fields().forEachRemaining(e ->
                    subset(e.getValue(), got.get(e.getKey()), path + "." + e.getKey(), errs));
            return;
        }
        if (want.isArray()) {
            if (!got.isArray() || want.size() != got.size()) {
                errs.add(path + ": array size expected " + want.size() + ", got "
                        + (got.isArray() ? got.size() : got.getNodeType()));
                return;
            }
            for (int i = 0; i < want.size(); i++) {
                subset(want.get(i), got.get(i), path + "[" + i + "]", errs);
            }
            return;
        }
        if (want.isBoolean()) {
            if (!got.isBoolean() || want.booleanValue() != got.booleanValue()) {
                errs.add(path + ": expected bool " + want.booleanValue() + ", got " + got);
            }
            return;
        }
        if (want.isNumber()) {
            if (!got.isNumber() || Math.abs(want.doubleValue() - got.doubleValue()) > TOL) {
                errs.add(path + ": expected number " + want + ", got " + got);
            }
            return;
        }
        if (want.isTextual()) {
            if (!got.isTextual() || !want.textValue().equals(got.textValue())) {
                errs.add(path + ": expected text " + want + ", got " + got);
            }
            return;
        }
        errs.add(path + ": 无法比较的节点类型 " + want.getNodeType());
    }

    private static void report(List<String> errs, String label) {
        if (!errs.isEmpty()) {
            fail(label + " 对账失败（" + errs.size() + " 处）：\n  " + String.join("\n  ", errs));
        }
    }

    // ------------------------------------------------------------------ JSON → 输入

    private static Path fixture(String rel) {
        return repo.resolve("docs/eval/fixtures").resolve(rel);
    }

    private static JsonNode readExpected(String name) throws Exception {
        return M.readTree(fixture("expected/" + name + ".expected.json").toFile());
    }

    private static String sha16(Path p) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p));
        return HexFormat.of().formatHex(digest).substring(0, 16);
    }

    private static ScoringInput.GoldenCase golden(JsonNode n) {
        return new ScoringInput.GoldenCase(
                text(n, "id"), text(n, "cat"), text(n, "q"), text(n, "expect_action"),
                expects(n.get("expect_sources")), text(n, "clause_key"), strings(n.get("tags")),
                text(n, "split"), objectMap(n.get("expect_fields")), expects(n.get("forbid_sources")),
                strings(n.get("forbid_policy_contains")), booleanNode(n.get("post_fix")),
                text(n, "gap_reason"), text(n, "difficulty"), text(n, "variant"),
                objectMap(n.get("precondition")));
    }

    private static List<ScoringInput.Expect> expects(JsonNode n) {
        if (n == null || !n.isArray()) {
            return List.of();
        }
        List<ScoringInput.Expect> out = new ArrayList<>();
        for (JsonNode e : n) {
            out.add(new ScoringInput.Expect(text(e, "policy_contains"), text(e, "clause_no"),
                    expects(e.get("alt"))));
        }
        return out;
    }

    /** 复刻 run_eval.py::_norm_attempt：error 题清空 sources / answer，turns 非数组当空。 */
    private static ScoringInput.Observation observation(JsonNode n) {
        String err = text(n, "error");
        List<ScoringInput.Source> src = new ArrayList<>();
        if (err == null && n.get("sources") != null && n.get("sources").isArray()) {
            for (JsonNode s : n.get("sources")) {
                src.add(new ScoringInput.Source(text(s, "policy"), text(s, "clauseNo"), text(s, "content")));
            }
        }
        String answer = err != null ? "" : (n.get("answer") != null && !n.get("answer").isNull()
                ? n.get("answer").asText() : "");
        List<ScoringInput.Turn> turns = new ArrayList<>();
        if (n.get("turns") != null && n.get("turns").isArray()) {
            for (JsonNode t : n.get("turns")) {
                turns.add(new ScoringInput.Turn(text(t, "question"), text(t, "status"),
                        number(t.get("clientMs")), text(t, "mode"), text(t, "retrievalMode"),
                        text(t, "gateReason"), objectMap(t.get("serverTimings"))));
            }
        }
        return new ScoringInput.Observation(
                src, answer, text(n, "mode"), text(n, "retrievalMode"), text(n, "gateReason"),
                objectMap(n.get("timings")), number(n.get("clientMs")), turns, err);
    }

    private static String text(JsonNode n, String key) {
        if (n == null || n.get(key) == null || n.get(key).isNull()) {
            return null;
        }
        return n.get(key).asText();
    }

    private static Double number(JsonNode n) {
        return n == null || n.isNull() || !n.isNumber() ? null : n.doubleValue();
    }

    private static Boolean booleanNode(JsonNode n) {
        return n == null || !n.isBoolean() ? null : n.booleanValue();
    }

    private static List<String> strings(JsonNode n) {
        if (n == null || !n.isArray()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode x : n) {
            if (x.isTextual()) {
                out.add(x.textValue());
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> objectMap(JsonNode n) {
        if (n == null || !n.isObject()) {
            return Map.of();
        }
        return M.convertValue(n, new TypeReference<Map<String, Object>>() {
        });
    }
}
