package com.pcmvp.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.util.regex.Pattern;

/**
 * DeepSeek统一客户端（OpenAI兼容 /chat/completions）：
 * 密钥集中持有、手机号/身份证脱敏前置、超时控制、调用全留痕。
 * 配置来源：界面配置（sys_model_provider 生效项）优先，其次环境变量 app.llm.*。
 * 演示降级：API不可用且demoFallback开启时返回提示（核心判定链路不依赖LLM，不受影响）。
 */
@Service
@EnableConfigurationProperties(LlmProperties.class)
public class DeepSeekClient {

    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern IDCARD = Pattern.compile("(?<!\\d)\\d{17}[0-9Xx](?!\\d)");

    /** 生效配置快照：DB 优先，没有则取环境变量 */
    private record Effective(String baseUrl, String apiKey, String model, String reasonerModel, int timeoutSeconds) {}

    private final LlmProperties props;
    private final LlmCallLogMapper logMapper;
    private final ModelConfigService modelConfigService;
    private final ObjectMapper om = new ObjectMapper();

    public DeepSeekClient(LlmProperties props, LlmCallLogMapper logMapper, ModelConfigService modelConfigService) {
        this.props = props;
        this.logMapper = logMapper;
        this.modelConfigService = modelConfigService;
    }

    /** 是否可用（当前生效配置有密钥；未配置时各调用方走确定性降级路径） */
    public boolean isConfigured() {
        String key = effective().apiKey();
        return key != null && !key.isBlank();
    }

    /** 单轮对话（system+user），返回assistant文本 */
    public String chat(String purpose, String system, String user) {
        return chat(purpose, system, user, false);
    }

    /** useReasoner=true 时优先切推理模型 */
    public String chat(String purpose, String system, String user, boolean useReasoner) {
        Effective eff = effective();
        String model = useReasoner && eff.reasonerModel() != null && !eff.reasonerModel().isBlank()
                ? eff.reasonerModel() : eff.model();
        String maskedUser = mask(user == null ? "" : user);
        long t0 = System.currentTimeMillis();
        String response;
        Integer promptTokens = null;
        Integer completionTokens = null;
        Integer totalTokens = null;
        int success = 0;
        try {
            ObjectNode body = om.createObjectNode();
            body.put("model", model);
            ArrayNode messages = body.putArray("messages");
            if (system != null && !system.isBlank()) {
                ObjectNode m = messages.addObject();
                m.put("role", "system");
                m.put("content", system);
            }
            ObjectNode m = messages.addObject();
            m.put("role", "user");
            m.put("content", maskedUser);
            body.put("stream", false);

            JsonNode resp;
            {
                // 以字节接收再由Jackson解析：DeepSeek响应的content-type不带charset，
                // 直接按String/JsonNode转换会走默认字符集导致中文乱码；byte[]无此问题
                // 地址用绝对URI拼：RestClient 的 baseUrl 在 uri 以 / 开头时会被替换，/v1 会丢
                byte[] raw = client(eff.timeoutSeconds()).post()
                        .uri(eff.baseUrl() + "/chat/completions")
                        .header("Authorization", "Bearer " + eff.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(byte[].class);
                resp = raw == null ? null : om.readTree(raw);
            }
            response = resp == null ? "" : sanitize(resp.path("choices").path(0).path("message").path("content").asText(""));

            // 真实 usage 解析：字段缺失 / 结构不符一律写 NULL，绝不阻断业务。
            // [待核实] DeepSeek /chat/completions 响应中 usage 的字段名与结构；
            // OpenAI 兼容接口通常为 prompt_tokens / completion_tokens / total_tokens。
            JsonNode usage = resp == null ? null : resp.path("usage");
            if (usage != null && usage.isObject()) {
                promptTokens = tokenOrNull(usage, "prompt_tokens");
                completionTokens = tokenOrNull(usage, "completion_tokens");
                Integer usageTotal = tokenOrNull(usage, "total_tokens");
                totalTokens = usageTotal != null ? usageTotal
                        : (promptTokens != null && completionTokens != null ? promptTokens + completionTokens : null);
            }
            // 成功判定：响应以 [LLM_UNAVAILABLE] 开头（降级提示）→ 0；其余 → 1。
            success = response.startsWith("[LLM_UNAVAILABLE]") ? 0 : 1;
        } catch (Exception e) {
            success = 0;
            if (props.isDemoFallback()) {
                response = "[LLM_UNAVAILABLE] DeepSeek API不可用（演示降级模式）。核心合规判定链路不依赖LLM，不受影响。原因: "
                        + e.getMessage();
            } else {
                throw new IllegalStateException("DeepSeek调用失败: " + e.getMessage(), e);
            }
        }
        saveLog(model, purpose, maskedUser, response, System.currentTimeMillis() - t0,
                promptTokens, completionTokens, totalTokens, success);
        return response;
    }

    /** 每次调用按当前生效配置构建（超时配置真正生效，换配置不用重启） */
    private RestClient client(int timeoutSeconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(Math.max(1, timeoutSeconds) * 1000);
        return RestClient.builder().requestFactory(factory).build();
    }

    private Effective effective() {
        ModelProvider p = modelConfigService.active();
        if (p != null) {
            String key;
            try {
                key = KeyCipher.decrypt(p.getApiKey());
            } catch (Exception e) {
                key = null; // 主密钥变更导致解不开 → 视为未配置，回退环境变量
            }
            if (key != null && !key.isBlank()) {
                int timeout = p.getTimeoutSeconds() == null ? props.getTimeoutSeconds() : p.getTimeoutSeconds();
                return new Effective(trimUrl(p.getBaseUrl()), key, p.getChatModel(),
                        p.getReasonerModel(), timeout);
            }
        }
        return new Effective(trimUrl(props.getBaseUrl()), props.getApiKey(),
                props.getModel(), props.getReasonerModel(), props.getTimeoutSeconds());
    }

    private String trimUrl(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private void saveLog(String model, String purpose, String promptMasked, String response, long latencyMs,
                         Integer promptTokens, Integer completionTokens, Integer totalTokens, int success) {
        try {
            LlmCallLog log = new LlmCallLog();
            log.setModel(model);
            log.setPurpose(purpose);
            log.setPromptMasked(truncate(promptMasked, 8000));
            log.setResponse(truncate(response, 8000));
            log.setLatencyMs(latencyMs);
            log.setCreatedAt(LocalDateTime.now());
            log.setPromptTokens(promptTokens);
            log.setCompletionTokens(completionTokens);
            log.setTotalTokens(totalTokens);
            // 用户身份来自 ThreadLocal；拆解等系统触发链路取不到时写 NULL，不报错。
            log.setUserId(UserContext.get());
            log.setSuccess(success);
            logMapper.insert(log);
        } catch (Exception ignored) {
            // 留痕失败不阻断业务（演示环境容忍）
        }
    }

    /** usage 字段缺失 / 非数字 → null（未采集），不抛异常 */
    private static Integer tokenOrNull(JsonNode usage, String field) {
        JsonNode v = usage.get(field);
        if (v == null || v.isNull() || !v.isNumber()) {
            return null;
        }
        return v.asInt();
    }

    private String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    /** 输出净化：剥离原生控制字符（LLM偶发输出含VT/FF等控制符，会破坏下游JSON序列化） */
    static String sanitize(String s) {
        return s == null ? "" : s.replaceAll("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]", "");
    }

    /** 敏感数据脱敏前置：手机号/身份证进模型前打码 */
    public static String mask(String s) {
        if (s == null) return "";
        String out = IDCARD.matcher(s).replaceAll(m -> m.group().substring(0, 4) + "**********" + m.group().substring(16));
        return PHONE.matcher(out).replaceAll(m -> m.group().substring(0, 3) + "****" + m.group().substring(7));
    }
}
