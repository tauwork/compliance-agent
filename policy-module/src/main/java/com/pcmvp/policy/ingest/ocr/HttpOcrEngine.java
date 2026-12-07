package com.pcmvp.policy.ingest.ocr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 通用 HTTP OCR 适配器：POST multipart/form-data 一页图片，解析返回的 JSON。
 * <p>不绑定具体厂商：文本字段可用 {@code app.ingest.ocr.text-field} 指定（支持 a.b.c），
 * 留空时按 text / result / words_result / lines 等常见结构自动探测。
 * 这也是为什么这里只依赖 JDK HttpClient，不引 SDK —— 换服务只改配置。
 */
@Component
public class HttpOcrEngine implements OcrEngine {

    private static final Logger log = LoggerFactory.getLogger(HttpOcrEngine.class);
    private static final List<String> TEXT_PATHS = List.of(
            "text", "data.text", "result.text", "data.result", "result");
    private static final List<String> LIST_PATHS = List.of(
            "words_result", "data.words_result", "lines", "data.lines", "results", "data.results");
    private static final List<String> CONFIDENCE_KEYS = List.of("confidence", "score", "probability");

    private final OcrProperties props;
    private final ObjectMapper om = new ObjectMapper();
    private final HttpClient client;

    public HttpOcrEngine(OcrProperties props) {
        this.props = props;
        this.client = HttpClient.newBuilder()
                // 必须钉死 HTTP/1.1：JDK 客户端默认会尝试 h2c 升级（Connection: Upgrade），
                // uvicorn/h11 会回 "Unsupported upgrade request" 并导致 multipart 体解析失败（422）。
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(Math.min(10, props.getTimeoutSeconds())))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public boolean available() {
        return props.usable();
    }

    @Override
    public String unavailableReason() {
        if (!props.isEnabled()) {
            return "OCR 服务未启用（app.ingest.ocr.enabled=false）";
        }
        return "OCR 服务地址未配置（app.ingest.ocr.endpoint）";
    }

    @Override
    public String name() {
        return props.getEngine() == null || props.getEngine().isBlank() ? "http-ocr" : props.getEngine();
    }

    @Override
    public OcrResult recognize(byte[] imageBytes, String filename) {
        if (!available()) {
            throw new OcrException(unavailableReason());
        }
        long begin = System.currentTimeMillis();
        String boundary = "----pcm" + UUID.randomUUID().toString().replace("-", "");
        byte[] body = multipart(boundary, imageBytes, filename);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(props.getEndpoint()))
                .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("Accept", "application/json, text/plain")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (props.getApiKey() != null && !props.getApiKey().isBlank()) {
            builder.header("Authorization", "Bearer " + props.getApiKey());
        }
        HttpResponse<byte[]> response;
        try {
            response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OcrException("OCR 调用被中断");
        } catch (Exception e) {
            // ConnectException 的 message 常常是 null，直接拼进提示会变成"不可达：null"
            String reason = e.getMessage();
            if (reason == null || reason.isBlank()) {
                reason = e.getClass().getSimpleName();
            }
            throw new OcrException("OCR 服务不可达（" + reason + "），请检查 OCR 地址与网络", e);
        }
        String raw = new String(response.body(), StandardCharsets.UTF_8);
        if (response.statusCode() / 100 != 2) {
            throw new OcrException("OCR 服务返回 " + response.statusCode() + "：" + brief(raw));
        }
        OcrResult result = parse(raw);
        log.info("ocr page done file={} chars={} confidence={} costMs={}",
                filename, result.text().length(), result.confidence(), System.currentTimeMillis() - begin);
        return result;
    }

    private OcrResult parse(String raw) {
        String body = raw == null ? "" : raw.trim();
        if (body.isEmpty()) {
            throw new OcrException("OCR 服务返回空响应");
        }
        JsonNode root;
        try {
            root = om.readTree(body);
        } catch (Exception e) {
            // 少数自建服务直接回纯文本；能拿到文字就不算失败
            return new OcrResult(body, null, name());
        }
        String configured = props.getTextField();
        if (configured != null && !configured.isBlank()) {
            JsonNode node = at(root, configured);
            String text = textOf(node);
            if (text != null) {
                return new OcrResult(text, confidenceOf(node, root), name());
            }
        }
        for (String path : TEXT_PATHS) {
            JsonNode node = at(root, path);
            String text = textOf(node);
            if (text != null) {
                return new OcrResult(text, confidenceOf(node, root), name());
            }
        }
        for (String path : LIST_PATHS) {
            JsonNode node = at(root, path);
            if (node != null && node.isArray()) {
                List<String> parts = new ArrayList<>();
                for (JsonNode item : node) {
                    String part = textOf(item);
                    if (part != null && !part.isBlank()) {
                        parts.add(part.trim());
                    }
                }
                if (!parts.isEmpty()) {
                    return new OcrResult(String.join("\n", parts), confidenceOf(node, root), name());
                }
            }
        }
        // 字段名完全对不上时，最后再递归找一遍 text/words
        String loose = deepFindText(root, 0);
        if (loose != null) {
            return new OcrResult(loose, confidenceOf(root, root), name());
        }
        throw new OcrException("OCR 服务返回里找不到文本字段，请检查 text-field 配置");
    }

    private JsonNode at(JsonNode root, String path) {
        if (root == null || path == null || path.isBlank()) {
            return null;
        }
        JsonNode cur = root;
        for (String key : path.split("\\.")) {
            if (cur == null) {
                return null;
            }
            cur = cur.get(key);
        }
        return cur;
    }

    /** 结点可能是字符串、数组、或带 text/words/content 的对象 */
    private String textOf(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode item : node) {
                String part = textOf(item);
                if (part != null && !part.isBlank()) {
                    parts.add(part.trim());
                }
            }
            return parts.isEmpty() ? null : String.join("\n", parts);
        }
        if (node.isObject()) {
            for (String key : List.of("text", "words", "content", "value")) {
                String text = textOf(node.get(key));
                if (text != null) {
                    return text;
                }
            }
        }
        return null;
    }

    /** 先看文本结点自身（如 words 数组带 score），再回落到整个响应根结点（常见于 text + confidence 平级） */
    private Double confidenceOf(JsonNode node, JsonNode root) {
        Double direct = confidenceOf(node);
        if (direct != null) {
            return direct;
        }
        return node == root ? null : confidenceOf(root);
    }

    private Double confidenceOf(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isNumber()) {
            return clamp(node.asDouble());
        }
        if (node.isArray()) {
            double sum = 0;
            int n = 0;
            for (JsonNode item : node) {
                Double c = confidenceOf(item);
                if (c != null) {
                    sum += c;
                    n++;
                }
            }
            return n == 0 ? null : clamp(sum / n);
        }
        if (node.isObject()) {
            for (String key : CONFIDENCE_KEYS) {
                JsonNode v = node.get(key);
                if (v != null && v.isNumber()) {
                    return clamp(v.asDouble());
                }
            }
        }
        return null;
    }

    private String deepFindText(JsonNode node, int depth) {
        if (node == null || depth > 4) {
            return null;
        }
        if (node.isObject()) {
            for (String key : List.of("text", "words")) {
                JsonNode v = node.get(key);
                if (v != null && v.isTextual() && !v.asText().isBlank()) {
                    return v.asText();
                }
            }
            var it = node.fields();
            while (it.hasNext()) {
                String found = deepFindText(it.next().getValue(), depth + 1);
                if (found != null) {
                    return found;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode item : node) {
                String found = deepFindText(item, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private byte[] multipart(String boundary, byte[] image, String filename) {
        String safeName = filename == null || filename.isBlank() ? "page.png" : filename.replace("\"", "");
        String contentType = safeName.toLowerCase().endsWith(".jpg") || safeName.toLowerCase().endsWith(".jpeg")
                ? "image/jpeg" : "image/png";
        ByteArrayOutputStream out = new ByteArrayOutputStream(image.length + 512);
        write(out, "--" + boundary + "\r\n");
        write(out, "Content-Disposition: form-data; name=\"" + props.getFileField() + "\"; filename=\""
                + safeName + "\"\r\n");
        write(out, "Content-Type: " + contentType + "\r\n\r\n");
        out.writeBytes(image);
        write(out, "\r\n--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    private void write(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    private Double clamp(double v) {
        if (v < 0) {
            return 0.0;
        }
        if (v > 1) {
            // 部分引擎给 0~100 分
            return v > 100 ? 1.0 : v / 100.0;
        }
        return v;
    }

    private String brief(String raw) {
        String s = raw.replaceAll("\\s+", " ").trim();
        return s.length() <= 200 ? s : s.substring(0, 200) + "…";
    }
}
