package com.pcmvp.policy.eval;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 守护 {@code EvalRunService#saveCaseResult} 里 INSERT 的<b>形状</b>：列清单、VALUES 占位符、
 * args 参数三者必须严格等长，且列清单必须含 {@code answer_full}。
 *
 * <p>为什么需要这个测试：这三样是手工对齐的，编译器不检查。2026-12-03 的端到端冒烟里，
 * 列清单漏了 {@code answer_full}（V23 把它设为 NOT NULL 无默认），而 args 仍然算了它的 sha256
 * 和 preview——结果每一题落库都抛 "null value in column answer_full violates not-null constraint"，
 * 判分器、聚合、报告全在线，唯独写不进去。单测（含判分器逐字段复现）全绿也没发现，
 * 因为没有任何单测走过落库 SQL。这个测试把"三者等长"变成编译期之外的一道自动化关卡。
 *
 * <p>读源码而不是连库：V21–V24 迁移、DB 都就绪，但这个断言只关心 Java 侧 SQL 的形状，
 * 用源码静态检查最稳，不依赖测试环境有没有 PG。若把 SQL 改成 MyBatis XML，本测试会失效，
 * 届时改成读对应 XML——总之要有一条断言守着"列数 = 占位数 = 参数数"。
 */
class EvalRunServiceSqlShapeTest {

    private static final Path SRC = Path.of("src/main/java/com/pcmvp/policy/eval/EvalRunService.java");

    /**
     * saveCaseResult 落库 SQL 的列 / 占位符 / 参数必须三者等长且包含 answer_full。
     */
    @Test
    void saveCaseResultSqlShapeIsAligned() throws IOException {
        String src = Files.readString(SRC, StandardCharsets.UTF_8);

        // 只看 saveCaseResult 方法体，避免误匹配文件里其它 INSERT
        int start = src.indexOf("public long saveCaseResult(");
        assertTrue(start >= 0, "找不到 saveCaseResult 方法");
        int end = src.indexOf("\n    }", start);
        assertTrue(end > start, "找不到 saveCaseResult 方法结尾");
        String body = src.substring(start, end);

        // 1) INSERT 列清单：INSERT INTO eval_case_result 后第一个 ( ... ) 里的列名
        Matcher cols = Pattern.compile(
                "INSERT INTO eval_case_result\\s*\\(([^)]*)\\)", Pattern.DOTALL).matcher(body);
        assertTrue(cols.find(), "找不到 saveCaseResult 的 INSERT 列清单");
        int columnCount = commaSeparatedCount(cols.group(1));
        String columnList = cols.group(1).replaceAll("\\s+", " ");

        // 2) VALUES 占位符：VALUES 后到 ON CONFLICT 之间的 ? 个数
        Matcher values = Pattern.compile(
                "VALUES\\s*(.*?)\\s*ON CONFLICT", Pattern.DOTALL).matcher(body);
        assertTrue(values.find(), "找不到 saveCaseResult 的 VALUES 子句");
        int placeholderCount = countChar(values.group(1), '?');

        // 3) args.add 次数（用 // 编号注释定位，排除 new ArrayList<>(45) 等干扰）
        Matcher args = Pattern.compile("args\\.add\\(", Pattern.DOTALL).matcher(body);
        int argCount = 0;
        while (args.find()) {
            argCount++;
        }

        assertEquals(45, columnCount, "INSERT 列数应为 45（44 + answer_full）");
        assertEquals(columnCount, placeholderCount,
                "VALUES 占位符数必须等于列数；列清单=" + columnList);
        assertEquals(columnCount, argCount,
                "args.add 次数必须等于列数；列清单=" + columnList);

        assertTrue(columnList.contains("answer_full"),
                "列清单必须包含 answer_full（V23 NOT NULL 无默认）");
        assertFalse(columnList.contains("answer_full, answer_full"),
                "answer_full 只能出现一次");
    }

    /** 数逗号分隔的列名个数：按行去空白后统计非空片段。 */
    private static int commaSeparatedCount(String csv) {
        int n = 0;
        for (String part : csv.split(",")) {
            if (!part.trim().isEmpty()) {
                n++;
            }
        }
        return n;
    }

    private static int countChar(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }
}
