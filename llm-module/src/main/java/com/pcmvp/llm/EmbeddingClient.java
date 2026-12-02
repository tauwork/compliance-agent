package com.pcmvp.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * TEI /embed 客户端。
 * <p>只负责 HTTP 与解析，模型配置、降级和任务编排在上层。
 * 调用失败抛异常，由通道/Worker 决定“空候选 + warn”还是“任务失败重试”。
 */
@Component
public class EmbeddingClient {

    private final ObjectMapper om = new ObjectMapper();
    private final RestClient client;

    public EmbeddingClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(30_000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    /** 单条编码。 */
    public float[] embed(String baseUrl, String apiKey, String text) {
        List<float[]> rows = embedBatch(baseUrl, apiKey, List.of(text));
        if (rows.isEmpty()) {
            throw new IllegalStateException("embedding 返回为空");
        }
        return rows.get(0);
    }

    /** 批量编码；返回顺序与输入一致。 */
    public List<float[]> embedBatch(String baseUrl, String apiKey, List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        String url = trim(baseUrl);
        if (url.isBlank()) {
            throw new IllegalStateException("embedding Base URL 未配置");
        }
        ObjectNode body = om.createObjectNode();
        ArrayNode inputs = body.putArray("inputs");
        for (String t : texts) {
            inputs.add(t == null ? "" : t);
        }
        RestClient.RequestBodySpec spec = client.post()
                .uri(url + "/embed")
                .contentType(MediaType.APPLICATION_JSON);
        if (apiKey != null && !apiKey.isBlank()) {
            spec = spec.header("Authorization", "Bearer " + apiKey);
        }
        byte[] raw = spec.body(body).retrieve().body(byte[].class);
        try {
            JsonNode root = raw == null ? null : om.readTree(raw);
            if (root == null || !root.isArray()) {
                throw new IllegalStateException("embedding 响应不是数组");
            }
            List<float[]> out = new ArrayList<>(root.size());
            for (JsonNode row : root) {
                if (!row.isArray() || row.isEmpty()) {
                    throw new IllegalStateException("embedding 响应维度为空");
                }
                float[] v = new float[row.size()];
                for (int i = 0; i < row.size(); i++) {
                    v[i] = (float) row.get(i).asDouble();
                }
                out.add(v);
            }
            if (out.size() != texts.size()) {
                throw new IllegalStateException("embedding 返回条数不一致: " + out.size() + "/" + texts.size());
            }
            return out;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("解析 embedding 响应失败: " + e.getMessage(), e);
        }
    }

    /** PgJDBC 不认 vector 类型：以 "[0.1,0.2,...]" 字符串传参，SQL 里 CAST(? AS vector)。 */
    public static String toPgVector(float[] vec) {
        StringBuilder sb = new StringBuilder(vec.length * 10 + 2);
        sb.append('[');
        for (int i = 0; i < vec.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(Locale.ROOT, "%.7f", vec[i]));
        }
        return sb.append(']').toString();
    }

    private static String trim(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
