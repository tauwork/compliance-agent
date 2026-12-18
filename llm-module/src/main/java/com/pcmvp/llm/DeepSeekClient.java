package com.pcmvp.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * DeepSeek统一客户端（OpenAI兼容 /chat/completions）：
 * 密钥集中持有、手机号/身份证脱敏前置、超时控制、调用全留痕。
 * 配置来源：<b>仅</b>界面配置（sys_model_provider 生效项）。没有 active provider、
 * 或密钥解不开、或解开的密钥为空，一律视为未配置（fail-closed），不再回退环境变量——
 * 这样"界面关掉 LLM"才真的等于"LLM 关闭"。
 * 演示降级：仅用于 API 调用失败时返回提示；未配置时直接返回降级提示或抛错，不产生任何外部请求。
 * 核心判定链路不依赖 LLM，不受影响。
 */
@Service
@EnableConfigurationProperties(LlmProperties.class)
public class DeepSeekClient {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekClient.class);
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    private static final Pattern IDCARD = Pattern.compile("(?<!\\d)\\d{17}[0-9Xx](?!\\d)");

    /** DB 配置没填超时时的兜底秒数；与 ModelConfigService.save() 的默认值一致。 */
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;

    /** 传输层瞬时失败的最大尝试次数（含首次）与每次重试前的等待毫秒数。 */
    private static final int MAX_ATTEMPTS = 3;
    private static final long[] RETRY_BACKOFF_MS = {500L, 1500L};

    /**
     * 结构化抽取类用途：输出必须是严格 JSON、条数受原文约束，用低温降低每次产出的抖动。
     * 对话/归因等生成型用途不在此列，保持模型默认温度。
     */
    private static final Set<String> STRUCTURED_PURPOSES = Set.of(
            "decompose", "scenario-classify", "lease_attachment_extract", "content_check",
            "content_equivalence");

    /** 生效配置快照：只由 DB 构造，null 表示未配置（不回退环境变量） */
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

    /** 是否可用（仅当 DB 里能取到可解密的密钥；未配置时各调用方走确定性降级路径） */
    public boolean isConfigured() {
        Effective eff = effective();
        return eff != null && eff.apiKey() != null && !eff.apiKey().isBlank();
    }

    /** 单轮对话（system+user），返回assistant文本 */
    public String chat(String purpose, String system, String user) {
        return chat(purpose, system, user, false);
    }

    /** useReasoner=true 时优先切推理模型 */
    public String chat(String purpose, String system, String user, boolean useReasoner) {
        Effective eff = effective();
        if (eff == null) {
            // 未配置 = 不发任何外部请求。调用方通常已用 isConfigured() 挡过，这里是兜底防线。
            log.warn("llm call skipped purpose={} reason=not configured (env fallback removed)", purpose);
            if (props.isDemoFallback()) {
                return "[LLM_UNAVAILABLE] DeepSeek未配置（环境变量兜底已移除）。请在系统管理→模型配置中启用 LLM。"
                        + "核心合规判定链路不依赖LLM，不受影响。";
            }
            throw new IllegalStateException("DeepSeek未配置：请在系统管理→模型配置中启用 LLM（不再支持环境变量兜底）");
        }
        String model = useReasoner && eff.reasonerModel() != null && !eff.reasonerModel().isBlank()
                ? eff.reasonerModel() : eff.model();
        String maskedUser = mask(user == null ? "" : user);
        long t0 = System.currentTimeMillis();
        String response = "";
        Integer promptTokens = null;
        Integer completionTokens = null;
        Integer totalTokens = null;
        int success = 0;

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
        Double temperature = temperatureFor(purpose);
        if (temperature != null) {
            body.put("temperature", temperature);
        }

        Exception lastEx = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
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
                lastEx = null;
                break;
            } catch (Exception e) {
                lastEx = e;
                if (attempt < MAX_ATTEMPTS && isRetryable(e)) {
                    long backoff = RETRY_BACKOFF_MS[attempt - 1];
                    log.warn("llm call failed, retry purpose={} model={} attempt={}/{} backoffMs={} reason={}",
                            purpose, model, attempt, MAX_ATTEMPTS, backoff,
                            truncate(redact(e.getMessage(), eff.apiKey()), 200));
                    try {
                        Thread.sleep(backoff);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }
                break;
            }
        }
        if (lastEx != null) {
            success = 0;
            String reason = redact(lastEx.getMessage(), eff.apiKey());
            log.warn("llm call failed purpose={} model={} demoFallback={} reason={}",
                    purpose, model, props.isDemoFallback(), truncate(reason, 200));
            if (props.isDemoFallback()) {
                response = "[LLM_UNAVAILABLE] DeepSeek API不可用（演示降级模式）。核心合规判定链路不依赖LLM，不受影响。原因: "
                        + lastEx.getMessage();
            } else {
                throw new IllegalStateException("DeepSeek调用失败: " + lastEx.getMessage(), lastEx);
            }
        }
        long latency = System.currentTimeMillis() - t0;
        saveLog(model, purpose, maskedUser, response, latency,
                promptTokens, completionTokens, totalTokens, success);
        log.info("llm call completed purpose={} model={} success={} latency={}ms totalTokens={}",
                purpose, model, success, latency, totalTokens);
        return response;
    }

    /** 仅传输层瞬时异常（连接失败/TLS 握手中断/超时等）与 429/5xx 可重试；4xx 配置错误、JSON 解析异常不重试 */
    private static boolean isRetryable(Exception e) {
        if (e instanceof ResourceAccessException rae) {
            return rae.getCause() instanceof IOException;
        }
        if (e instanceof RestClientResponseException rre) {
            int code = rre.getStatusCode().value();
            return code == 429 || code >= 500;
        }
        return false;
    }

    private static String redact(String reason, String apiKey) {
        if (reason != null && apiKey != null) {
            return reason.replace(apiKey, "****");
        }
        return reason;
    }

    /** 每次调用按当前生效配置构建（超时配置真正生效，换配置不用重启） */
    private RestClient client(int timeoutSeconds) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout(Math.max(1, timeoutSeconds) * 1000);
        return RestClient.builder().requestFactory(factory).build();
    }

    /** 结构化抽取类用途返回配置的低温；其余用途返回 null（不传，保持模型默认）。 */
    private Double temperatureFor(String purpose) {
        if (purpose == null || !STRUCTURED_PURPOSES.contains(purpose)) {
            return null;
        }
        double t = props.getStructuredTemperature();
        return t < 0 ? null : t;
    }

    /**
     * 每次调用按当前 DB 配置构建快照（换配置不用重启）。
     *
     * <p><b>只认界面配置，不读环境变量</b>：没有 active provider、密钥解密失败、或解开后为空，
     * 统一返回 {@code null}（fail-closed）。历史实现在这里回退 {@code app.llm.*}，导致界面关掉
     * LLM 后只要环境里有 {@code DEEPSEEK_API_KEY} 就会被"复活"，与"界面关=LLM关"的裁定冲突。
     */
    private Effective effective() {
        ModelProvider p = modelConfigService.active();
        if (p == null) {
            return null;
        }
        String key;
        try {
            key = KeyCipher.decrypt(p.getApiKey());
        } catch (Exception e) {
            // 主密钥变更导致解不开 → 视为未配置。绝不回退 env。
            log.warn("decrypt active model key failed id={} — LLM treated as unconfigured (fail-closed)", p.getId(), e);
            return null;
        }
        if (key == null || key.isBlank()) {
            return null;
        }
        int timeout = p.getTimeoutSeconds() == null ? DEFAULT_TIMEOUT_SECONDS : p.getTimeoutSeconds();
        return new Effective(trimUrl(p.getBaseUrl()), key, p.getChatModel(), p.getReasonerModel(), timeout);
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
            LlmCallLog row = new LlmCallLog();
            row.setModel(model);
            row.setPurpose(purpose);
            row.setPromptMasked(truncate(promptMasked, 8000));
            row.setResponse(truncate(response, 8000));
            row.setLatencyMs(latencyMs);
            row.setCreatedAt(LocalDateTime.now());
            row.setPromptTokens(promptTokens);
            row.setCompletionTokens(completionTokens);
            row.setTotalTokens(totalTokens);
            // 用户身份来自 ThreadLocal；拆解等系统触发链路取不到时写 NULL，不报错。
            row.setUserId(UserContext.get());
            row.setSuccess(success);
            logMapper.insert(row);
        } catch (Exception e) {
            // 留痕失败不阻断业务（演示环境容忍）
            log.warn("save llm call log failed purpose={} model={}", purpose, model, e);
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
