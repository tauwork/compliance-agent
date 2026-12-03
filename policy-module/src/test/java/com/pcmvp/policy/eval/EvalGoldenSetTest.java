package com.pcmvp.policy.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code golden_snapshot} 入库形态的契约：<b>必须带原文，且原文重算的哈希等于 {@code golden_sha256}</b>。
 *
 * <p>这条为什么值得单独测：V23 的
 * {@code ck_eval_run_golden_snapshot_integrity} 用
 * {@code sha256(convert_to(golden_snapshot->>'text','UTF8')) = golden_sha256} 做数据库级校验。
 * 一旦有人把 {@code snapshotPayload()} "简化"成直接存结构化 JSON（看起来更整齐、还能用 SQL 查字段），
 * 那条约束会在<b>每一次建单</b>上失败——而失败发生在生产建单路径，不在测试里。
 *
 * <p>同理，若有人把 {@code text} 换成 {@code json.readTree(bytes).toString()}
 * （Jackson 重新序列化），哈希也会变：这就是"规范化之后算不出文件哈希"那件事。
 */
class EvalGoldenSetTest {

    private static final String GOLDEN_JSON = """
            {
              "meta": {"version": "v3"},
              "cases": [
                {"id": "D01", "split": "dev", "question": "资产处置要走什么程序？"},
                {"id": "D02", "split": "dev",  "question": "𠀀 区生僻字也算正文"}
              ]
            }
            """;

    @Test
    void snapshotPayloadKeepsRawTextAndItsHashMatchesTheFingerprint(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("golden.json");
        Files.writeString(file, GOLDEN_JSON, StandardCharsets.UTF_8);

        EvalGoldenSet.Snapshot s = new EvalGoldenSet(new ObjectMapper(), file.toString()).load();
        assertTrue(s.ok(), "应读到 golden：" + s.error());
        assertEquals(2, s.total());

        Map<String, Object> payload = s.snapshotPayload();
        String text = (String) payload.get("text");
        String sha = (String) payload.get("sha256");

        // 计算口径必须是 UTF-8 字节（不是平台默认字符集、更不是 String.hashCode）
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(sha, sha256Hex(utf8), "text 的 UTF-8 字节哈希必须等于 payload.sha256");
        assertEquals(s.sha256(), sha, "payload.sha256 必须就是 golden_sha256 那一列要写的值");

        // 与"文件字节哈希"对齐：这正是 run_eval.py 的 sha256_of(path) 口径，
        // 也是 DB 约束重算的那一份。三者必须相等，否则脚本报告与库里对不上账。
        assertEquals(sha256Hex(Files.readAllBytes(file)), sha, "必须与文件字节哈希一致（run_eval.py 口径）");
    }

    @Test
    void supplementaryPlaneCharactersSurviveTheRoundTrip(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("golden.json");
        Files.writeString(file, GOLDEN_JSON, StandardCharsets.UTF_8);

        EvalGoldenSet.Snapshot s = new EvalGoldenSet(new ObjectMapper(), file.toString()).load();
        String text = (String) s.snapshotPayload().get("text");

        assertTrue(text.contains("\uD840\uDC00"), "U+20000 必须原样保留在快照里（不能被替换成 ? 或转义）");
        // 这条断言就是 DB 约束的 Java 等价物：字符串 → UTF-8 字节 → sha256，必须与入库指纹相等。
        // 若用 String.length()（这里为 4 个 code unit 区间的 2）或 codePointCount 做校验，都会在这里露馅。
        assertEquals(s.sha256(), sha256Hex(text.getBytes(StandardCharsets.UTF_8)),
                "含补充平面字符时，重算哈希仍须等于 golden_sha256");
    }

    @Test
    void structuredJsonReserializationWouldBreakTheInvariant(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("golden.json");
        Files.writeString(file, GOLDEN_JSON, StandardCharsets.UTF_8);

        EvalGoldenSet.Snapshot s = new EvalGoldenSet(new ObjectMapper(), file.toString()).load();

        // 对照组：把 JSON 解析后重新序列化（"更整齐"的做法），哈希就变了。
        // 这条用例的作用是证明"为什么不能存结构化 JSONB"，而不是说明结构化作法可用。
        ObjectMapper json = new ObjectMapper();
        String reserialized = json.writeValueAsString(json.readTree(Files.readAllBytes(file)));
        assertNotEquals(s.sha256(), sha256Hex(reserialized.getBytes(StandardCharsets.UTF_8)),
                "重新序列化后的哈希必然与文件字节哈希不同——这就是必须带原文的原因");
    }

    /**
     * 读不到 golden 时不允许"生成一个空快照"混过 NOT NULL：宁可建单失败。
     *
     * <p>这里直接构造带 {@code error} 的 Snapshot，而不是用一个不存在的路径去 {@code load()}——
     * 因为 {@code load()} 有多路径候选（配置路径 → docs/eval/golden-set-v3.json → 容器内路径），
     * 在仓库里跑测试时那些候选**会真的读到文件**，于是"路径不存在"这个前提根本不成立。
     * 测的是守卫本身，不是候选逻辑。
     */
    @Test
    void snapshotPayloadRefusesWhenGoldenUnreadable() {
        EvalGoldenSet.Snapshot broken =
                new EvalGoldenSet.Snapshot(null, null, null, null, Map.of(), 0, "读不到 golden");
        assertThrows(IllegalStateException.class, broken::snapshotPayload,
                "golden 未读到时必须抛异常，不能返回空快照让 NOT NULL 变成摆设");
        // 顺带钉住：空 text 也不能蒙过自洽校验（否则 DB 的 CHECK 会在生产建单时才炸）
        EvalGoldenSet.Snapshot emptyText =
                new EvalGoldenSet.Snapshot("/tmp/x.json", "v3", "deadbeef", "", Map.of("dev", 1), 1, null);
        assertThrows(IllegalStateException.class, emptyText::snapshotPayload,
                "text 与 sha256 不自洽时必须抛异常");
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
