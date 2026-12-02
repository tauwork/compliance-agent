package com.pcmvp.llm;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型接入配置的读写与连通性测试。
 * 密钥只在这里解密，对外只给脱敏值。
 * <p>B 阶段起按 model_type 隔离：LLM / EMBEDDING / RERANKER。
 * 默认项也是“每种类型各一个”，setDefault 必须先按类型收窄，否则会清掉对话模型默认。
 * <p>不注入 DeepSeekClient（DeepSeekClient 依赖本类，避免循环依赖）。
 */
@Service
public class ModelConfigService {

    private static final Logger log = LoggerFactory.getLogger(ModelConfigService.class);

    private final ModelProviderMapper mapper;
    private final ObjectMapper om = new ObjectMapper();

    public ModelConfigService(ModelProviderMapper mapper) {
        this.mapper = mapper;
        // 启动期即触发密钥派生，主密钥缺失的告警不用等到第一次调用才出现
        KeyCipher.ensureReady();
    }

    /** 全部配置：默认项在前 */
    public List<ModelProvider> list() {
        return mapper.selectList(new LambdaQueryWrapper<ModelProvider>()
                .orderByDesc(ModelProvider::getIsDefault)
                .orderByAsc(ModelProvider::getId));
    }

    /** 按类型列出：页面三个 Tab */
    public List<ModelProvider> list(String modelType) {
        String type = ModelTypes.normalize(modelType);
        return mapper.selectList(new LambdaQueryWrapper<ModelProvider>()
                .eq(ModelProvider::getModelType, type)
                .orderByDesc(ModelProvider::getIsDefault)
                .orderByAsc(ModelProvider::getId));
    }

    public ModelProvider get(Long id) {
        return id == null ? null : mapper.selectById(id);
    }

    /** 当前生效的对话配置：启用 + 默认 + 已填密钥；没有返回 null（回退环境变量） */
    public ModelProvider active() {
        return active(ModelTypes.LLM);
    }

    /**
     * 当前生效的某类型配置：启用 + 默认。
     * <p>LLM 必须有密钥；本地 TEI 的 embedding/rerank 不要求密钥。
     */
    public ModelProvider active(String modelType) {
        String type = ModelTypes.normalize(modelType);
        LambdaQueryWrapper<ModelProvider> w = new LambdaQueryWrapper<ModelProvider>()
                .eq(ModelProvider::getEnabled, true)
                .eq(ModelProvider::getIsDefault, true)
                .eq(ModelProvider::getModelType, type)
                .orderByAsc(ModelProvider::getId)
                .last("LIMIT 1");
        if (ModelTypes.LLM.equals(type)) {
            w.isNotNull(ModelProvider::getApiKey).ne(ModelProvider::getApiKey, "");
        }
        List<ModelProvider> rows = mapper.selectList(w);
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    /** 新增或更新；更新时 apiKey 为空表示不修改密钥 */
    public ModelProvider save(ModelProvider in) {
        in.setBaseUrl(trimUrl(in.getBaseUrl()));
        if (in.getId() == null) {
            in.setModelType(ModelTypes.normalize(in.getModelType()));
        }
        normalizeModelFields(in);
        if (in.getId() == null) {
            in.setApiKey(KeyCipher.encrypt(in.getApiKey()));
            if (in.getProvider() == null || in.getProvider().isBlank()) {
                in.setProvider(ModelTypes.LLM.equals(in.getModelType()) ? "openai-compatible" : "tei");
            }
            if (in.getEnabled() == null) in.setEnabled(true);
            if (in.getIsDefault() == null) in.setIsDefault(false);
            if (in.getTimeoutSeconds() == null) in.setTimeoutSeconds(60);
            mapper.insert(in);
            log.info("model provider created id={} type={} provider={} model={} default={}",
                    in.getId(), in.getModelType(), in.getProvider(), in.getChatModel(), in.getIsDefault());
            return mapper.selectById(in.getId());
        }
        ModelProvider old = mapper.selectById(in.getId());
        if (old == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "配置不存在");
        }
        // 没传类型表示沿用旧类型，避免只改名称把 embedding 变成 LLM
        if (in.getModelType() == null || in.getModelType().isBlank()) {
            in.setModelType(old.getModelType());
        } else {
            in.setModelType(ModelTypes.normalize(in.getModelType()));
        }
        // 密钥留空 → 沿用原密文；填了才重新加密
        in.setApiKey(in.getApiKey() == null || in.getApiKey().isBlank()
                ? old.getApiKey() : KeyCipher.encrypt(in.getApiKey()));
        if (in.getProvider() == null || in.getProvider().isBlank()) in.setProvider(old.getProvider());
        if (in.getEnabled() == null) in.setEnabled(old.getEnabled());
        if (in.getIsDefault() == null) in.setIsDefault(old.getIsDefault());
        if (in.getTimeoutSeconds() == null) in.setTimeoutSeconds(old.getTimeoutSeconds());
        if (in.getDim() == null) in.setDim(old.getDim());
        if (in.getMaxTokens() == null) in.setMaxTokens(old.getMaxTokens());
        if (in.getModelName() == null) in.setModelName(old.getModelName());
        // 不允许把类型改掉后仍保留旧默认：跨类型默认交给 setDefault 显式操作
        if (!ModelTypes.normalize(old.getModelType()).equals(in.getModelType())) {
            in.setIsDefault(false);
        }
        mapper.updateById(in);
        log.info("model provider updated id={} type={} provider={} model={} default={} enabled={}",
                in.getId(), in.getModelType(), in.getProvider(), in.getChatModel(),
                in.getIsDefault(), in.getEnabled());
        return mapper.selectById(in.getId());
    }

    /**
     * 设为默认：只清空“同一类型”的默认标记，再置目标。
     * <p>这是 §5.2 的回归点：老实现会清掉全部默认，设 embedding 默认把 LLM 默认也清掉。
     */
    @Transactional
    public void setDefault(Long id) {
        ModelProvider target = mapper.selectById(id);
        if (target == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "配置不存在");
        }
        String type = ModelTypes.normalize(target.getModelType());
        mapper.update(null, new LambdaUpdateWrapper<ModelProvider>()
                .eq(ModelProvider::getModelType, type)
                .set(ModelProvider::getIsDefault, false));
        mapper.update(null, new LambdaUpdateWrapper<ModelProvider>()
                .eq(ModelProvider::getId, id)
                .set(ModelProvider::getIsDefault, true));
        log.info("model provider set default id={} type={}", id, type);
    }

    public void toggle(Long id, boolean enabled) {
        int rows = mapper.update(null, new LambdaUpdateWrapper<ModelProvider>()
                .eq(ModelProvider::getId, id)
                .set(ModelProvider::getEnabled, enabled));
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "配置不存在");
        }
        log.info("model provider toggle id={} enabled={}", id, enabled);
    }

    /** 物理删除；删的若是默认项，不自动改选别的（回退环境变量） */
    public void delete(Long id) {
        if (mapper.deleteById(id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "配置不存在");
        }
        log.info("model provider deleted id={}", id);
    }

    /**
     * 取某条配置的明文密钥：仅供「编辑已保存配置时点测试连接」内部使用，绝不出接口。
     * 解密失败返回 null。
     */
    public String plainKey(Long id) {
        ModelProvider p = mapper.selectById(id);
        if (p == null) return null;
        try {
            return KeyCipher.decrypt(p.getApiKey());
        } catch (Exception e) {
            log.warn("decrypt model key failed id={}", id, e);
            return null;
        }
    }

    /** 兼容旧调用：按对话模型测试。 */
    public Map<String, Object> test(String baseUrl, String apiKey, String model, int timeoutSeconds) {
        return test(baseUrl, apiKey, model, timeoutSeconds, ModelTypes.LLM);
    }

    /**
     * 用传入值测连通性，不落库、不写调用日志表。
     * <p>LLM → /chat/completions；EMBEDDING → /embed 并探测维数；RERANKER → /rerank 并读分数区间。
     */
    public Map<String, Object> test(String baseUrl, String apiKey, String model,
                                    int timeoutSeconds, String modelType) {
        String type = ModelTypes.normalize(modelType);
        if (ModelTypes.EMBEDDING.equals(type)) {
            return testEmbedding(baseUrl, apiKey, model, timeoutSeconds);
        }
        if (ModelTypes.RERANKER.equals(type)) {
            return testRerank(baseUrl, apiKey, model, timeoutSeconds);
        }
        return testChat(baseUrl, apiKey, model, timeoutSeconds);
    }

    private Map<String, Object> testChat(String baseUrl, String apiKey, String model, int timeoutSeconds) {
        Map<String, Object> out = baseResult(model);
        String url = trimUrl(baseUrl);
        String mdl = model == null ? "" : model.trim();
        if (url.isBlank() || mdl.isBlank()) {
            out.put("message", "请先填写 Base URL 与对话模型");
            return out;
        }
        if (apiKey == null || apiKey.isBlank()) {
            out.put("message", "请先填写 API Key");
            return out;
        }

        RestClient client = client(timeoutSeconds);
        long t0 = System.currentTimeMillis();
        try {
            ObjectNode body = om.createObjectNode();
            body.put("model", mdl);
            ArrayNode messages = body.putArray("messages");
            ObjectNode msg = messages.addObject();
            msg.put("role", "user");
            msg.put("content", "ping");
            body.put("max_tokens", 1);
            body.put("stream", false);

            // 绝对 URI（不设 baseUrl，避免 /v1 被 uri 的起始斜杠替换掉）；byte[] 接收规避字符集乱码
            byte[] raw = client.post()
                    .uri(url + "/chat/completions")
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(byte[].class);
            JsonNode resp = raw == null ? null : om.readTree(raw);
            String content = resp == null ? ""
                    : resp.path("choices").path(0).path("message").path("content").asText("");
            int ms = (int) (System.currentTimeMillis() - t0);
            out.put("ok", true);
            out.put("latencyMs", ms);
            out.put("message", content == null || content.isBlank() ? "连接正常" : content.trim());
            log.info("model connectivity test type=LLM model={} ok=true latency={}ms", mdl, ms);
        } catch (Exception e) {
            fail(out, t0, e, apiKey, "LLM", mdl);
        }
        return out;
    }

    private Map<String, Object> testEmbedding(String baseUrl, String apiKey, String model, int timeoutSeconds) {
        Map<String, Object> out = baseResult(model);
        String url = trimUrl(baseUrl);
        if (url.isBlank()) {
            out.put("message", "请先填写 Base URL");
            return out;
        }
        RestClient client = client(timeoutSeconds);
        long t0 = System.currentTimeMillis();
        try {
            ObjectNode body = om.createObjectNode();
            ArrayNode inputs = body.putArray("inputs");
            inputs.add("ping");
            byte[] raw = post(client, url + "/embed", apiKey, body);
            JsonNode resp = raw == null ? null : om.readTree(raw);
            // TEI 返回 [[...]]；取第一段长度作为维度
            JsonNode first = resp != null && resp.isArray() ? resp.path(0) : null;
            int dim = first != null && first.isArray() ? first.size() : 0;
            int ms = (int) (System.currentTimeMillis() - t0);
            out.put("ok", dim > 0);
            out.put("latencyMs", ms);
            out.put("dim", dim);
            out.put("message", dim > 0 ? "连接正常，维度 " + dim : "接口有响应，但未读到向量维度");
            log.info("model connectivity test type=EMBEDDING model={} ok={} dim={} latency={}ms",
                    model, dim > 0, dim, ms);
        } catch (Exception e) {
            fail(out, t0, e, apiKey, "EMBEDDING", model);
        }
        return out;
    }

    private Map<String, Object> testRerank(String baseUrl, String apiKey, String model, int timeoutSeconds) {
        Map<String, Object> out = baseResult(model);
        String url = trimUrl(baseUrl);
        if (url.isBlank()) {
            out.put("message", "请先填写 Base URL");
            return out;
        }
        RestClient client = client(timeoutSeconds);
        long t0 = System.currentTimeMillis();
        try {
            ObjectNode body = om.createObjectNode();
            body.put("query", "ping");
            ArrayNode texts = body.putArray("texts");
            texts.add("ping");
            texts.add("pong");
            byte[] raw = post(client, url + "/rerank", apiKey, body);
            JsonNode resp = raw == null ? null : om.readTree(raw);
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            int n = 0;
            if (resp != null && resp.isArray()) {
                for (JsonNode item : resp) {
                    JsonNode score = item.get("score");
                    if (score != null && score.isNumber()) {
                        min = Math.min(min, score.asDouble());
                        max = Math.max(max, score.asDouble());
                        n++;
                    }
                }
            }
            int ms = (int) (System.currentTimeMillis() - t0);
            out.put("ok", n > 0);
            out.put("latencyMs", ms);
            out.put("scoreMin", n > 0 ? min : null);
            out.put("scoreMax", n > 0 ? max : null);
            out.put("message", n > 0
                    ? "连接正常，分数区间 [" + fmt(min) + ", " + fmt(max) + "]"
                    : "接口有响应，但未读到 relevance score");
            log.info("model connectivity test type=RERANKER model={} ok={} score=[{},{}] latency={}ms",
                    model, n > 0, min, max, ms);
        } catch (Exception e) {
            fail(out, t0, e, apiKey, "RERANKER", model);
        }
        return out;
    }

    private Map<String, Object> baseResult(String model) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", false);
        out.put("latencyMs", 0);
        out.put("model", model == null ? "" : model.trim());
        return out;
    }

    private void fail(Map<String, Object> out, long t0, Exception e, String apiKey,
                      String type, String model) {
        int ms = (int) (System.currentTimeMillis() - t0);
        out.put("ok", false);
        out.put("latencyMs", ms);
        out.put("message", "连接失败：" + safeMessage(e.getMessage(), apiKey));
        log.warn("model connectivity test type={} model={} ok=false latency={}ms reason={}",
                type, model, ms, safeMessage(e.getMessage(), apiKey));
    }

    private RestClient client(int timeoutSeconds) {
        int readSeconds = Math.max(1, Math.min(timeoutSeconds <= 0 ? 60 : timeoutSeconds, 20));
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(readSeconds * 1000);
        return RestClient.builder().requestFactory(factory).build();
    }

    private byte[] post(RestClient client, String uri, String apiKey, ObjectNode body) {
        RestClient.RequestBodySpec spec = client.post()
                .uri(uri)
                .contentType(MediaType.APPLICATION_JSON);
        if (apiKey != null && !apiKey.isBlank()) {
            spec = spec.header("Authorization", "Bearer " + apiKey);
        }
        return spec.body(body).retrieve().body(byte[].class);
    }

    private void normalizeModelFields(ModelProvider in) {
        String chat = in.getChatModel() == null ? "" : in.getChatModel().trim();
        String name = in.getModelName() == null ? "" : in.getModelName().trim();
        if (chat.isEmpty()) {
            in.setChatModel(name.isEmpty() ? null : name);
        }
        if (name.isEmpty() && !chat.isEmpty()) {
            in.setModelName(chat);
        }
    }

    /** 异常信息里若意外带了密钥则替换掉，再截断 */
    private String safeMessage(String msg, String apiKey) {
        String s = msg == null ? "未知错误" : msg;
        if (apiKey != null && !apiKey.isBlank()) s = s.replace(apiKey, "****");
        s = s.replaceAll("[\\r\\n]+", " ").trim();
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }

    private String trimUrl(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
