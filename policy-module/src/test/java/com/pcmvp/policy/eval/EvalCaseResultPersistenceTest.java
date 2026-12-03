package com.pcmvp.policy.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.eval.scoring.CaseVerdict;
import com.pcmvp.policy.eval.scoring.ScoringInput;
import com.pcmvp.policy.search.SearchProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 防退化：saveCaseResult 的 INSERT 列清单 / VALUES 占位符 / args 必须三者严格对齐，
 * 且 answer_full 必须是兜底后的原文。此前漏了 answer_full 列，V23 的 NOT NULL
 * 约束让第一次端到端执行在第一题就 409。
 *
 * <p>这里用 JdbcTemplate mock 捕获真实 SQL 与参数，不需要连真库。
 */
class EvalCaseResultPersistenceTest {

    @Test
    void insertColumnsPlaceholdersAndArgsAreAligned() {
        Captured c = save("普通答案文本");

        assertEquals(45, c.columns, "列清单应有 45 列（含 answer_full）");
        assertEquals(45, c.placeholders, "VALUES 占位符数必须与列数一致");
        assertEquals(45, c.args.length, "args 数必须与列数一致");
        assertTrue(c.sql.contains("answer_sha256, answer_full, question"),
                "answer_full 必须在 answer_sha256 之后、question 之前");
        assertEquals("普通答案文本", c.args[18], "第 19 个参数必须是 answer_full 原文");
        assertEquals(sha256("普通答案文本"), c.args[17], "第 18 个参数必须是 answer_full 的 sha256");
    }

    @Test
    void nullAnswerIsStoredAsEmptyStringAndShaMatchesV23Constraint() {
        Captured c = save(null);

        assertEquals("", c.args[18], "answerFull=null 时落库必须是空串，不是 null");
        assertEquals(sha256(""), c.args[17], "sha256 必须按空串算，满足 ck_eval_case_answer_full_integrity");
        assertEquals(0, c.args[16], "answer_chars 也按空串算");
    }

    @Test
    void unicodeAnswerIsStoredVerbatim() {
        String unicode = "资产转让第8条 🏛️ 扩展B区汉字 \uD840\uDC00 与 emoji 😀";
        Captured c = save(unicode);

        assertEquals(unicode, c.args[18], "answer_full 不得截断/trim/归一");
        assertEquals(sha256(unicode), c.args[17], "sha256 按 UTF-8 原文算");
        assertEquals(unicode.codePointCount(0, unicode.length()), c.args[16],
                "answer_chars 按 code point 计，与 V23 列注释一致");
    }

    // ------------------------------------------------------------------ 夹具

    private Captured save(String answerFull) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        EvalRunService service = new EvalRunService(jdbc, new ObjectMapper(),
                mock(EvalTierService.class), mock(EvalExperimentService.class),
                mock(EvalGoldenSet.class), mock(ObjectProvider.class), new SearchProperties());

        service.saveCaseResult(1L, input(answerFull), verdict(), answerFull, null);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        org.mockito.Mockito.verify(jdbc).queryForObject(sql.capture(), eq(Long.class), args.capture());
        String s = sql.getValue();
        int open = s.indexOf('(', s.indexOf("INSERT INTO eval_case_result"));
        int close = s.indexOf(')', open);
        int nColumns = s.substring(open + 1, close).split(",").length;
        int valuesAt = s.indexOf("VALUES (", close);
        String values = s.substring(valuesAt, s.indexOf("ON CONFLICT", valuesAt));
        long nPlaceholders = values.chars().filter(ch -> ch == '?').count();
        return new Captured(s, nColumns, (int) nPlaceholders, args.getValue());
    }

    private record Captured(String sql, int columns, int placeholders, Object[] args) {
    }

    private static ScoringInput input(String answer) {
        ScoringInput.GoldenCase g = new ScoringInput.GoldenCase(
                "Q1", "matrix", "测试题", "recall", List.of(), null, List.of(), "dev",
                Map.of(), List.of(), List.of(), false, null, "easy", "verbatim", Map.of());
        ScoringInput.Observation o = new ScoringInput.Observation(
                List.of(), answer == null ? "" : answer, "demo-fallback", null, null,
                Map.of(), 1.0, List.of(), null);
        return new ScoringInput(g, o, List.of(o));
    }

    /** 判分器产出在本测试里只作为落库入参，全部给中性值；saveCaseResult 不判分。 */
    private static CaseVerdict verdict() {
        return new CaseVerdict(
                "Q1", "matrix", "测试题", "recall", "easy", "verbatim", null, List.of(), "dev",
                false, "A", null, false, false, null, "demo-fallback", null, null,
                List.of(), null, Map.of(), 1.0, List.of(),
                0, 0, 0, null, false, true, null, null,
                false, true, true, true, false, false, false, 0.0, 0.0,
                List.of(), List.of(), List.of(), "pass", List.of(),
                List.of(), List.of(), Map.of(), null);
    }

    private static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
