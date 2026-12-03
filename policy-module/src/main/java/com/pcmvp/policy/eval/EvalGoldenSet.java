package com.pcmvp.policy.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * golden 评测集的唯一读取入口（网格预览与 run 建单共用）。
 *
 * <p>为什么抽出来：题数与 {@code golden_sha256} 是两条不同路径都要用的东西——
 * 预览要算 {@code caseCount}，建 run 要写 {@code eval_run.golden_sha256}（NOT NULL）。
 * 如果各写一份路径候选和 sha 计算，迟早出现"预览说 60 题、run 记的是另一版 sha"。
 *
 * <p><b>每次调用都重新读文件，不缓存</b>：golden 正在被持续补题，缓存会让
 * 预览的题数与实际要跑的题数不一致。文件只有十几 KB，代价可忽略。
 */
@Component
public class EvalGoldenSet {

    private static final Logger log = LoggerFactory.getLogger(EvalGoldenSet.class);

    /**
     * 读到的 golden 集快照。{@code error != null} 表示没读到，其余字段不可用。
     *
     * <p>{@code text} 是文件<b>原始文本</b>（按 UTF-8 解码，不解 <code>\r\n</code>、不去 BOM）。
     * 它存在的唯一理由是：{@code golden_sha256} 是 {@code sha256(文件字节)}（与
     * {@code run_eval.py} 的 {@code sha256_of(path)} 同一口径），而把 golden 解析成结构化 JSONB
     * 再存库之后，**再也无法从库里重算出同一个哈希**。所以入库时必须原样带上这段文本，
     * 详见 {@link #snapshotPayload()}。
     */
    public record Snapshot(String path, String version, String sha256, String text,
                           Map<String, Integer> bySplit, int total, String error) {

        public boolean ok() {
            return error == null && total > 0;
        }

        /** split=all 返回总数；dev/heldout 返回对应题数；找不到返回 null。 */
        public Integer caseCount(String split) {
            if (!ok()) {
                return null;
            }
            if ("all".equals(split)) {
                return total;
            }
            return bySplit.get(split);
        }

        /**
         * 入库形态：{@code {"sha256": ..., "version": ..., "text": <golden 原文>}}。
         *
         * <p><b>为什么不是"把 golden 解析成结构化 JSONB 直接存"</b>：JSONB 会规范化
         * （键重排、去空白、数字归一），规范化之后 {@code sha256} 与文件字节不再相等，
         * 于是"历史 run 可重判"就只剩一句口号——库里那份快照没法自证它就是当年那一版。
         * 带上原文后，{@code eval_run.ck_eval_run_golden_snapshot_integrity} 可以在 DB 层
         * 用 {@code sha256(convert_to(golden_snapshot->>'text','UTF8'))} 重算并与
         * {@code golden_sha256} 比对：<b>这条不变量有数据库背书，不再靠代码承诺</b>。
         * 判分侧读 {@code golden_snapshot->>'text'} 再解析即可。
         *
         * <p>本方法自带一次自洽校验：若 {@code text} 重算的哈希与 {@code sha256} 不等，
         * 说明读文件与算哈希用了两份字节（编码/截断问题），<b>直接抛异常不建单</b>——
         * 宁可本次不建，也不要写进一行"指纹说 A、快照是 B"的 run。
         */
        public Map<String, Object> snapshotPayload() {
            if (!ok()) {
                throw new IllegalStateException("golden 未读到，不能生成快照：" + error);
            }
            // 必须写成 EvalGoldenSet.sha256(...)：record 组件 sha256() 的访问器会遮蔽外层的静态方法，
            // 直接写 sha256(bytes) 会解析到那个零参访问器上，报"不适用"。
            String recomputed = EvalGoldenSet.sha256(text.getBytes(StandardCharsets.UTF_8));
            if (!recomputed.equals(sha256)) {
                throw new IllegalStateException(
                        "golden 快照与指纹不自洽：text 重算=" + recomputed + "，记录值=" + sha256
                                + "（path=" + path + "）；拒绝建单");
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sha256", sha256);
            m.put("version", version);
            m.put("path", path);
            m.put("text", text);
            return m;
        }
    }

    private final ObjectMapper json;
    private final String configuredPath;

    public EvalGoldenSet(ObjectMapper json,
                         @Value("${app.eval.golden-path:docs/eval/golden-set-v3.json}") String configuredPath) {
        this.json = json;
        this.configuredPath = configuredPath;
    }

    /** 宽容版：读不到返回带 error 的快照，不抛异常（预览用）。 */
    public Snapshot load() {
        List<String> tried = new ArrayList<>();
        for (String candidate : candidates()) {
            if (candidate == null || candidate.isBlank() || tried.contains(candidate)) {
                continue;
            }
            tried.add(candidate);
            Path p = Path.of(candidate);
            if (!Files.isRegularFile(p)) {
                continue;
            }
            try {
                byte[] bytes = Files.readAllBytes(p);
                JsonNode root = json.readTree(bytes);
                String version = root.path("meta").path("version").asText("");
                Map<String, Integer> bySplit = new LinkedHashMap<>();
                int total = 0;
                for (JsonNode c : root.path("cases")) {
                    bySplit.merge(c.path("split").asText("dev"), 1, Integer::sum);
                    total++;
                }
                if (total == 0) {
                    log.warn("golden 集 cases 为空 path={}", candidate);
                    continue;
                }
                // 原文与哈希必须来自<b>同一份字节</b>：这里用 bytes 直接解码，
                // 而不是拿 Jackson 的解析结果反序列化回去（那样会规范化，哈希就变了）。
                String text = new String(bytes, StandardCharsets.UTF_8);
                return new Snapshot(p.toAbsolutePath().toString(), version, sha256(bytes), text,
                        bySplit, total, null);
            } catch (Exception e) {
                log.warn("读取 golden 集失败 path={} err={}", candidate, e.toString());
            }
        }
        return new Snapshot(null, null, null, null, Map.of(), 0,
                "无法读取 golden 集（已尝试：" + String.join(", ", tried)
                        + "）：题数与耗时估算未计算。容器内请把 docs/eval 以只读方式挂到 /app/docs/eval，"
                        + "或用 app.eval.golden-path / EVAL_GOLDEN_PATH 指向实际路径。");
    }

    /**
     * 严格版：读不到直接 500（建 run 用）。
     * <p>建 run 必须有 {@code golden_sha256}（列是 NOT NULL）。宁可本次不建，
     * 也不要拿一个猜的值写进去——那一列是事后判定"两次 run 是否同题库可比"的依据。
     */
    public Snapshot require() {
        Snapshot s = load();
        if (!s.ok()) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, s.error());
        }
        return s;
    }

    private List<String> candidates() {
        List<String> c = new ArrayList<>();
        c.add(configuredPath);
        c.add("docs/eval/golden-set-v3.json");
        c.add("../docs/eval/golden-set-v3.json");
        c.add("/app/docs/eval/golden-set-v3.json");
        return c;
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 计算失败", e);
        }
    }
}
