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

/**
 * TEI /rerank 客户端。
 * <p>返回项里的 index 对应输入 texts 下标；score 是否落在 [0,1] 取决于模型与版本，
 * 接入前必须先用“测试连接”确认区间，再决定门禁绝对阈值。
 */
@Component
public class RerankClient {

    private final ObjectMapper om = new ObjectMapper();
    private final RestClient client;

    public RerankClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(30_000);
        this.client = RestClient.builder().requestFactory(factory).build();
    }

    public record Score(int index, double score) {
    }

    public List<Score> rerank(String baseUrl, String apiKey, String query, List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        String url = trim(baseUrl);
        if (url.isBlank()) {
            throw new IllegalStateException("rerank Base URL 未配置");
        }
        ObjectNode body = om.createObjectNode();
        body.put("query", query == null ? "" : query);
        ArrayNode arr = body.putArray("texts");
        for (String t : texts) {
            arr.add(t == null ? "" : t);
        }
        RestClient.RequestBodySpec spec = client.post()
                .uri(url + "/rerank")
                .contentType(MediaType.APPLICATION_JSON);
        if (apiKey != null && !apiKey.isBlank()) {
            spec = spec.header("Authorization", "Bearer " + apiKey);
        }
        byte[] raw = spec.body(body).retrieve().body(byte[].class);
        try {
            JsonNode root = raw == null ? null : om.readTree(raw);
            if (root == null || !root.isArray()) {
                throw new IllegalStateException("rerank 响应不是数组");
            }
            List<Score> out = new ArrayList<>(root.size());
            for (JsonNode item : root) {
                int idx = item.path("index").asInt(-1);
                JsonNode score = item.get("score");
                if (idx >= 0 && idx < texts.size() && score != null && score.isNumber()) {
                    out.add(new Score(idx, score.asDouble()));
                }
            }
            return out;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("解析 rerank 响应失败: " + e.getMessage(), e);
        }
    }

    private static String trim(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
