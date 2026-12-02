package com.pcmvp.system.controller;

import com.pcmvp.llm.KeyCipher;
import com.pcmvp.llm.LlmProperties;
import com.pcmvp.llm.ModelConfigService;
import com.pcmvp.llm.ModelProvider;
import com.pcmvp.llm.ModelTypes;
import com.pcmvp.policy.search.SearchModelService;
import com.pcmvp.system.domain.SysRole;
import com.pcmvp.system.domain.SysUser;
import com.pcmvp.system.mapper.SysRoleMapper;
import com.pcmvp.system.mapper.SysUserMapper;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型接入配置管理（仅系统管理员）。
 * 放在 app 模块的 system 包下：需要 sys_user 做管理员校验，而 llm 模块不依赖 system。
 * 响应一律走视图对象，实体里的 api_key 密文和明文都不出接口。
 */
@RestController
@RequestMapping("/api/system/models")
public class ModelConfigController {

    private final ModelConfigService service;
    private final LlmProperties props;
    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SearchModelService searchModelService;

    public ModelConfigController(ModelConfigService service, LlmProperties props,
                                 SysUserMapper userMapper, SysRoleMapper roleMapper,
                                 SearchModelService searchModelService) {
        this.service = service;
        this.props = props;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.searchModelService = searchModelService;
    }

    /** 列表 + 当前生效来源（database / env / none） */
    @GetMapping
    public Map<String, Object> list(@RequestHeader(value = "X-User-Id", required = false) Long userId) {
        requireAdmin(userId);
        // 生效来源以「真能解密出密钥」为准：主密钥变过时库里那条解不开，实际已回退环境变量
        ModelProvider active = service.active();
        String source;
        if (active != null && service.plainKey(active.getId()) != null) {
            source = "database";
        } else if (props.getApiKey() != null && !props.getApiKey().isBlank()) {
            source = "env";
        } else {
            source = "none";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("activeSource", source);
        Map<String, String> byType = new LinkedHashMap<>();
        for (String type : List.of(ModelTypes.LLM, ModelTypes.EMBEDDING, ModelTypes.RERANKER)) {
            ModelProvider p = service.active(type);
            byType.put(type, p == null ? "none" : "database");
        }
        out.put("activeSourceByType", byType);
        out.put("items", service.list().stream().map(this::view).toList());
        return out;
    }

    /** 新增（允许先存配置后填密钥） */
    @PostMapping
    public Map<String, Object> create(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                      @RequestBody Map<String, Object> body) {
        requireAdmin(userId);
        ModelProvider in = new ModelProvider();
        fill(in, body);
        validate(in);
        return view(service.save(in));
    }

    /** 修改；apiKey 为空/不传表示不修改密钥 */
    @PutMapping("/{id}")
    public Map<String, Object> update(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                      @PathVariable Long id,
                                      @RequestBody Map<String, Object> body) {
        requireAdmin(userId);
        ModelProvider in = new ModelProvider();
        in.setId(id);
        fill(in, body);
        validate(in);
        return view(service.save(in));
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                      @PathVariable Long id) {
        requireAdmin(userId);
        service.delete(id);
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/default")
    public Map<String, Object> setDefault(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                          @PathVariable Long id) {
        requireAdmin(userId);
        // 先校验：维度已探测 + 该维度有 HNSW 索引；失败不改默认
        searchModelService.beforeSetDefault(id);
        service.setDefault(id);
        int enqueued = searchModelService.afterSetDefault(id);
        return Map.of("ok", true, "enqueued", enqueued);
    }

    @PutMapping("/{id}/toggle")
    public Map<String, Object> toggle(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                      @PathVariable Long id,
                                      @RequestParam boolean enabled) {
        requireAdmin(userId);
        service.toggle(id, enabled);
        return Map.of("ok", true);
    }

    /** 测试连接：用表单当前值，不落库；编辑已保存配置且未重填密钥时，可带 id 复用库里的密钥 */
    @PostMapping("/test")
    public Map<String, Object> test(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                    @RequestBody Map<String, Object> body) {
        requireAdmin(userId);
        String key = str(body.get("apiKey"));
        Long id = longVal(body.get("id"));
        if ((key == null || key.isBlank()) && id != null) {
            key = service.plainKey(id);
        }
        int timeout = 60;
        Long t = longVal(body.get("timeoutSeconds"));
        if (t != null) timeout = t.intValue();
        String type = str(body.get("modelType"));
        if (type == null && id != null) {
            ModelProvider saved = service.get(id);
            if (saved != null) type = saved.getModelType();
        }
        String model = str(body.get("model"));
        if (model == null || model.isBlank()) model = str(body.get("chatModel"));
        return service.test(str(body.get("baseUrl")), key, model, timeout, type);
    }

    /** 管理员校验：所有端点（含 GET）都要过 */
    private void requireAdmin(Long userId) {
        SysUser u = userMapper.selectById(userId == null ? 1L : userId);
        SysRole r = u == null ? null : roleMapper.selectById(u.getRoleId());
        if (r == null || !"admin".equals(r.getCode())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅系统管理员可访问模型配置");
        }
    }

    /** 入参落到实体：null 表示不传，交给 service 决定沿用旧值 */
    private void fill(ModelProvider in, Map<String, Object> body) {
        if (body.containsKey("name")) in.setName(str(body.get("name")));
        if (body.containsKey("provider")) in.setProvider(str(body.get("provider")));
        if (body.containsKey("baseUrl")) in.setBaseUrl(str(body.get("baseUrl")));
        if (body.containsKey("apiKey")) in.setApiKey(str(body.get("apiKey")));
        if (body.containsKey("modelType")) in.setModelType(ModelTypes.normalize(str(body.get("modelType"))));
        if (body.containsKey("modelName")) in.setModelName(str(body.get("modelName")));
        if (body.containsKey("chatModel")) in.setChatModel(str(body.get("chatModel")));
        if (body.containsKey("reasonerModel")) in.setReasonerModel(str(body.get("reasonerModel")));
        if (body.containsKey("remark")) in.setRemark(str(body.get("remark")));
        Long dim = longVal(body.get("dim"));
        if (dim != null) in.setDim(dim.intValue());
        Long maxTokens = longVal(body.get("maxTokens"));
        if (maxTokens != null) in.setMaxTokens(maxTokens.intValue());
        Long timeout = longVal(body.get("timeoutSeconds"));
        if (timeout != null) in.setTimeoutSeconds(timeout.intValue());
        Boolean enabled = bool(body.get("enabled"));
        if (enabled != null) in.setEnabled(enabled);
        Boolean isDefault = bool(body.get("isDefault"));
        if (isDefault != null) in.setIsDefault(isDefault);
    }

    /** 必填与格式校验；不合法直接 400 */
    private void validate(ModelProvider in) {
        if (in.getModelType() != null) {
            in.setModelType(ModelTypes.normalize(in.getModelType()));
        }
        if (isBlank(in.getChatModel()) && !isBlank(in.getModelName())) {
            in.setChatModel(in.getModelName());
        }
        if (isBlank(in.getName()) || isBlank(in.getBaseUrl()) || isBlank(in.getChatModel())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "名称、Base URL、模型名称均不能为空");
        }
        String url = in.getBaseUrl().trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Base URL 必须以 http:// 或 https:// 开头");
        }
        if (in.getTimeoutSeconds() != null && (in.getTimeoutSeconds() < 5 || in.getTimeoutSeconds() > 300)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "超时秒数需在 5–300 之间");
        }
    }

    /** 视图对象：密钥只给脱敏值；解密失败返回 **** 提示重填，不让接口 500 */
    private Map<String, Object> view(ModelProvider p) {
        boolean hasKey = p.getApiKey() != null && !p.getApiKey().isBlank();
        String masked = "";
        if (hasKey) {
            try {
                masked = KeyCipher.maskKey(KeyCipher.decrypt(p.getApiKey()));
            } catch (Exception e) {
                masked = "****";
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("name", p.getName());
        m.put("provider", p.getProvider());
        m.put("modelType", ModelTypes.normalize(p.getModelType()));
        m.put("modelName", p.getModelName());
        m.put("baseUrl", p.getBaseUrl());
        m.put("hasKey", hasKey);
        m.put("apiKeyMasked", masked);
        m.put("chatModel", p.getChatModel());
        m.put("reasonerModel", p.getReasonerModel());
        m.put("dim", p.getDim());
        m.put("maxTokens", p.getMaxTokens());
        m.put("timeoutSeconds", p.getTimeoutSeconds());
        m.put("enabled", p.getEnabled());
        m.put("isDefault", p.getIsDefault());
        m.put("remark", p.getRemark());
        m.put("lastTestAt", p.getLastTestAt());
        m.put("lastTestOk", p.getLastTestOk());
        m.put("lastTestMs", p.getLastTestMs());
        return m;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static Long longVal(Object v) {
        if (v == null || v.toString().isBlank()) return null;
        try {
            return Long.valueOf(v.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean bool(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        String s = v.toString().trim();
        if (s.isEmpty()) return null;
        return Boolean.valueOf(s);
    }
}
