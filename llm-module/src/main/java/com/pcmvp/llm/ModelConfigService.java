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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型接入配置的读写与连通性测试。
 * 密钥只在这里解密，对外只给脱敏值。
 * 不注入 DeepSeekClient（DeepSeekClient 依赖本类，避免循环依赖）。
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

    /** 当前生效配置：启用 + 默认 + 已填密钥；没有返回 null（回退环境变量） */
    public ModelProvider active() {
        List<ModelProvider> rows = mapper.selectList(new LambdaQueryWrapper<ModelProvider>()
                .eq(ModelProvider::getEnabled, true)
                .eq(ModelProvider::getIsDefault, true)
                .isNotNull(ModelProvider::getApiKey)
                .ne(ModelProvider::getApiKey, "")
                .orderByAsc(ModelProvider::getId)
                .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 新增或更新；更新时 apiKey 为空表示不修改密钥 */
    public ModelProvider save(ModelProvider in) {
        in.setBaseUrl(trimUrl(in.getBaseUrl()));
        if (in.getId() == null) {
            in.setApiKey(KeyCipher.encrypt(in.getApiKey()));
            if (in.getProvider() == null || in.getProvider().isBlank()) in.setProvider("openai-compatible");
            if (in.getEnabled() == null) in.setEnabled(true);
            if (in.getIsDefault() == null) in.setIsDefault(false);
            if (in.getTimeoutSeconds() == null) in.setTimeoutSeconds(60);
            mapper.insert(in);
            log.info("model provider created id={} provider={} model={} default={}",
                    in.getId(), in.getProvider(), in.getChatModel(), in.getIsDefault());
            return mapper.selectById(in.getId());
        }
        ModelProvider old = mapper.selectById(in.getId());
        if (old == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "配置不存在");
        }
        // 密钥留空 → 沿用原密文；填了才重新加密
        in.setApiKey(in.getApiKey() == null || in.getApiKey().isBlank()
                ? old.getApiKey() : KeyCipher.encrypt(in.getApiKey()));
        if (in.getProvider() == null || in.getProvider().isBlank()) in.setProvider(old.getProvider());
        if (in.getEnabled() == null) in.setEnabled(old.getEnabled());
        if (in.getIsDefault() == null) in.setIsDefault(old.getIsDefault());
        if (in.getTimeoutSeconds() == null) in.setTimeoutSeconds(old.getTimeoutSeconds());
        mapper.updateById(in);
        log.info("model provider updated id={} provider={} model={} default={} enabled={}",
                in.getId(), in.getProvider(), in.getChatModel(), in.getIsDefault(), in.getEnabled());
        return mapper.selectById(in.getId());
    }

    /** 设为默认：先清空所有默认标记，再置目标 */
    @Transactional
    public void setDefault(Long id) {
        if (mapper.selectById(id) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "配置不存在");
        }
        mapper.update(null, new LambdaUpdateWrapper<ModelProvider>()
                .set(ModelProvider::getIsDefault, false));
        mapper.update(null, new LambdaUpdateWrapper<ModelProvider>()
                .eq(ModelProvider::getId, id)
                .set(ModelProvider::getIsDefault, true));
        log.info("model provider set default id={}", id);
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

    /**
     * 用传入值测连通性，不落库、不写调用日志表。
     * 不复用 DeepSeekClient（它会反过来依赖本类，形成循环依赖）。
     */
    public Map<String, Object> test(String baseUrl, String apiKey, String model, int timeoutSeconds) {
        Map<String, Object> out = new LinkedHashMap<>();
        String url = trimUrl(baseUrl);
        String mdl = model == null ? "" : model.trim();
        if (url.isBlank() || mdl.isBlank()) {
            out.put("ok", false);
            out.put("latencyMs", 0);
            out.put("model", mdl);
            out.put("message", "请先填写 Base URL 与对话模型");
            return out;
        }
        if (apiKey == null || apiKey.isBlank()) {
            out.put("ok", false);
            out.put("latencyMs", 0);
            out.put("model", mdl);
            out.put("message", "请先填写 API Key");
            return out;
        }

        int readSeconds = Math.max(1, Math.min(timeoutSeconds <= 0 ? 60 : timeoutSeconds, 20));
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(readSeconds * 1000);
        RestClient client = RestClient.builder().requestFactory(factory).build();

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
            out.put("model", mdl);
            out.put("message", content == null || content.isBlank() ? "连接正常" : content.trim());
            log.info("model connectivity test model={} ok=true latency={}ms", mdl, ms);
        } catch (Exception e) {
            int ms = (int) (System.currentTimeMillis() - t0);
            out.put("ok", false);
            out.put("latencyMs", ms);
            out.put("model", mdl);
            out.put("message", "连接失败：" + safeMessage(e.getMessage(), apiKey));
            log.warn("model connectivity test model={} ok=false latency={}ms reason={}",
                    mdl, ms, safeMessage(e.getMessage(), apiKey));
        }
        return out;
    }

    /** 异常信息里若意外带了密钥则替换掉，再截断 */
    private String safeMessage(String msg, String apiKey) {
        String s = msg == null ? "未知错误" : msg;
        if (apiKey != null && !apiKey.isBlank()) s = s.replace(apiKey, "****");
        s = s.replaceAll("[\\r\\n]+", " ").trim();
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    private String trimUrl(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
