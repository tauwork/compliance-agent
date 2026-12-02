# 实现任务：模型配置管理（界面维护 LLM 接入）

> 目标：把「改环境变量才能换模型」变成「系统管理里配一张卡片，填 Base URL / API Key / 模型名，测试通过即生效」。
> 参照形态：服务商卡片列表 + 编辑弹窗 + 测试连接 + 设为默认。

---

## 0. 硬性约束（先看这段）

1. **只改本文档列出的文件**，不做无关重构。
2. **不引入新依赖**（加解密用 JDK 自带的 JCE，HTTP 用已有的 RestClient）。
3. **不动** `policy / rule / audit / remediation / agent` 的业务代码，不改判定逻辑。
4. **迁移编号用 `V10`**——`V9__agent_chat.sql` 已被「对话历史」占用，不要覆盖。
5. **API Key 绝不以明文落库、绝不出现在任何接口响应里**。这条是本次任务的核心验收项。
6. 代码风格跟随现有代码：4 空格缩进、Lombok、中文简要注释、不写单元测试。

---

## 1. 项目事实（已核实，不用重新调查）

**路径**：`D:/project/complicance-agent`

**技术栈**：Spring Boot 3 + Java 21 + MyBatis-Plus 3.5.7 + Flyway + MySQL；前端 Vue 3 + Element Plus。

**关键既有代码**：

| 位置 | 现状 |
|---|---|
| `llm-module/.../LlmProperties.java` | `@ConfigurationProperties(prefix="app.llm")`，字段 `baseUrl / apiKey / model / reasonerModel / timeoutSeconds / demoFallback` |
| `llm-module/.../DeepSeekClient.java` | 构造时 `RestClient.builder().baseUrl(props.getBaseUrl()).build()`；调用用 `uri("/chat/completions")`；**没配任何超时**（`timeoutSeconds` 从未被使用） |
| `llm-module/.../DeepSeekClient.java` | `isConfigured()` 判断 `apiKey` 是否为空；失败且 `demoFallback` 时返回 `[LLM_UNAVAILABLE]` 开头的串 |
| `llm-module/.../LlmCallLogMapper.java` | 在 `com.pcmvp.llm` 包下，`@MapperScan` 已包含该包（递归），新增 mapper 无需改启动类 |
| `app/.../system/SystemCatalog.java` | 菜单目录，角色权限只认这里的 key |
| `app/.../system/controller/SystemController.java` | 已有 `/api/system/*`；`bootstrap` 从 `X-User-Id` header 取用户 |
| `web/src/App.vue` | 左侧菜单 `groups` 硬编码，按 `session.menus` 过滤 |
| `web/src/main.js` | 路由硬编码 `routes` 数组 |
| `application.yml` | `app.llm.*` 从环境变量读，`timeout-seconds: 60` |
| 全局异常处理 | **不存在** `@ControllerAdvice`，要返回 403/404 用 `ResponseStatusException` |

---

## 2. 数据层

### 2.1 新建 `app/src/main/resources/db/migration/V10__model_provider.sql`

```sql
-- 大模型接入配置：界面可维护，替代改环境变量重启
CREATE TABLE sys_model_provider (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(64) NOT NULL COMMENT '显示名，如 DeepSeek 主力模型',
  provider VARCHAR(32) NOT NULL DEFAULT 'openai-compatible' COMMENT '协议类型，暂只支持 OpenAI 兼容',
  base_url VARCHAR(255) NOT NULL COMMENT '完整地址，含 /v1，如 https://api.deepseek.com/v1',
  api_key VARCHAR(1024) COMMENT 'AES-GCM 密文，格式 v1:base64iv:base64data',
  chat_model VARCHAR(128) NOT NULL COMMENT '对话模型，如 deepseek-chat',
  reasoner_model VARCHAR(128) COMMENT '推理模型，可空',
  timeout_seconds INT NOT NULL DEFAULT 60,
  enabled TINYINT NOT NULL DEFAULT 1,
  is_default TINYINT NOT NULL DEFAULT 0,
  remark VARCHAR(255),
  last_test_at DATETIME,
  last_test_ok TINYINT,
  last_test_ms INT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_default (is_default, enabled)
) COMMENT '大模型接入配置';

-- 菜单授权：模型配置只给系统管理员
INSERT INTO sys_role_menu (role_id, menu_key)
SELECT r.id, '/system/models' FROM sys_role r WHERE r.code = 'admin';

-- 初始一条 DeepSeek，密钥留空由界面填写
INSERT INTO sys_model_provider
  (name, provider, base_url, api_key, chat_model, reasoner_model, enabled, is_default, remark)
VALUES
  ('DeepSeek 主力模型', 'openai-compatible', 'https://api.deepseek.com/v1', NULL,
   'deepseek-chat', 'deepseek-reasoner', 1, 1, '官方 OpenAI 兼容接口');
```

### 2.2 实体 `com.pcmvp.llm.ModelProvider`

字段与表一一对应，风格照 `AgentAnalysis`（`@Getter @Setter @NoArgsConstructor @TableName @TableId(AUTO)`），时间用 `LocalDateTime`，布尔用 `Boolean`。
**不要**把 `api_key` 的明文塞进实体的 getter 返回——实体持有的是密文，解密只在 service 内部做。

### 2.3 Mapper `com.pcmvp.llm.ModelProviderMapper`

```java
@Mapper
public interface ModelProviderMapper extends BaseMapper<ModelProvider> {}
```

---

## 3. 密钥处理

新建 `com.pcmvp.llm.KeyCipher`（`final` 工具类，私有构造）。

**算法**：`AES/GCM/NoPadding`，256 位密钥，12 字节随机 IV，128 位 tag。

**存库格式**：`v1:<Base64(iv)>:<Base64(ciphertext)>`

**主密钥来源顺序**：
1. 环境变量 `APP_SECRET_KEY`
2. 配置项 `app.llm.secret-key`
3. 都没有 → 用内置字符串 `pcm-local-dev-secret`，并在启动日志打 `WARN`（POC 可接受，生产必须配环境变量）

**密钥派生**：不要要求调用方提供 32 字节，直接 `SHA-256(secret)` 取 32 字节作为 AES 密钥，任何长度的字符串都能用。

方法契约：
- `String encrypt(String plain)` — null 或空串返回 null
- `String decrypt(String stored)` — null/空返回 null；**不以 `v1:` 开头的视为历史明文，原样返回**（便于手工插数据时不炸）

**脱敏**：新建 `maskKey(String plain)`：
- 空 → `""`
- 长度 ≤ 8 → `"****"`
- 否则 → 前 3 位 + `"****"` + 后 4 位（如 `sk-****3f2a`）

---

## 4. 服务层 `com.pcmvp.llm.ModelConfigService`

| 方法 | 行为 |
|---|---|
| `List<ModelProvider> list()` | 按 `is_default DESC, id ASC` |
| `ModelProvider active()` | `enabled=1 AND is_default=1 AND api_key IS NOT NULL AND api_key<>''`，取第一条；没有返回 **null** |
| `ModelProvider save(ModelProvider in)` | 新增或更新。**更新时 `apiKey` 为空或 null 表示"不修改密钥"**，保留原密文；非空则加密后写入。`baseUrl` 去尾部 `/` |
| `void setDefault(Long id)` | 事务内先把所有行 `is_default=0`，再把目标置 1 |
| `void toggle(Long id, boolean enabled)` | 更新 enabled |
| `void delete(Long id)` | 物理删除。若删的是默认项，删后不自动选别的（回退环境变量） |
| `Map<String,Object> test(String baseUrl, String apiKey, String model, int timeoutSeconds)` | **用传入值测连通，不落库、不写日志表**。返回 `{ok, latencyMs, model, message}` |

**test 的实现要求（重要）**：
- **不要复用 `DeepSeekClient`**——`DeepSeekClient` 会依赖 `ModelConfigService`，形成循环依赖。
- 自己建一个 `RestClient`，用 `SimpleClientHttpRequestFactory`，连接超时 5 秒、读取超时取 `min(timeoutSeconds, 20)` 秒。
- 发 `POST {baseUrl}/chat/completions`，body：`{"model": model, "messages":[{"role":"user","content":"ping"}], "max_tokens":1, "stream":false}`。
- 收到 2xx 且能解析出 `choices` → `ok=true`，`message` 取 `choices[0].message.content` 或 `"连接正常"`；否则 `ok=false`，`message` 带 HTTP 状态或异常信息（**不要回显密钥**）。
- 响应体按 `byte[]` 接收再用 Jackson 解析（沿用 `DeepSeekClient` 里注释说明的字符集原因）。
- 测试结果若想回写 `last_test_at/last_test_ok/last_test_ms`，只在**按 id 测已保存配置**时写；按表单值测不写库。为简化，本次可以统一不写库，前端只展示当次结果。

---

## 5. 改造 `DeepSeekClient`

### 5.1 去掉构造期固定 baseUrl

删除 `this.rest = RestClient.builder().baseUrl(...).build()`。
改为每次调用时按当前生效配置构建：

```java
private RestClient client(int timeoutSeconds) {
    SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
    f.setConnectTimeout(5_000);
    f.setReadTimeout(timeoutSeconds * 1000);
    return RestClient.builder().requestFactory(f).build();
}
```

### 5.2 解析生效配置

```java
private Effective effective() {
    ModelProvider p = modelConfigService.active();
    if (p != null) {
        return new Effective(p.getBaseUrl(), KeyCipher.decrypt(p.getApiKey()),
                p.getChatModel(), p.getReasonerModel(), p.getTimeoutSeconds());
    }
    return new Effective(props.getBaseUrl(), props.getApiKey(),
            props.getModel(), props.getReasonerModel(), props.getTimeoutSeconds());
}
```

`Effective` 用私有 record 承载 `baseUrl / apiKey / model / reasonerModel / timeoutSeconds`。

### 5.3 请求地址（关键坑）

**不要**用 `api/baseUrl + uri("/chat/completions")`——`RestClient` 的 base path 在 uri 以 `/` 开头时会被替换，`/v1` 会丢。

正确写法：不设 baseUrl，直接传绝对 URI：

```java
byte[] raw = client(eff.timeoutSeconds()).post()
        .uri(eff.baseUrl() + "/chat/completions")
        .header("Authorization", "Bearer " + eff.apiKey())
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .retrieve()
        .body(byte[].class);
```

`baseUrl` 已在保存时去掉尾部 `/`，所以只会拼出一个斜杠。

### 5.4 其余保持

- `isConfigured()` 改为判断 `effective().apiKey()` 非空
- 模型选择：`useReasoner` 时用 `effective().reasonerModel()`，为空则回落到 `model()`
- 失败降级逻辑、`mask()`、`sanitize()`、`saveLog()` 全部不变
- 依赖注入：构造器新增 `ModelConfigService`（注意循环依赖：`ModelConfigService` **不能**注入 `DeepSeekClient`）

---

## 6. 接口层：新建 `com.pcmvp.system.controller.ModelConfigController`

放在 **app 模块的 system 包**下（要复用 `sys_user` 做管理员校验，而 llm 模块不依赖 system）。

### 6.1 统一的 admin 校验

```java
private void requireAdmin(Long userId) {
    SysUser u = userMapper.selectById(userId == null ? 1L : userId);
    SysRole r = u == null ? null : roleMapper.selectById(u.getRoleId());
    if (r == null || !"admin".equals(r.getCode())) {
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅系统管理员可访问模型配置");
    }
}
```

所有端点（含 GET）开头都调一次。`userId` 一律从 header `X-User-Id` 取。

### 6.2 端点

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/system/models` | 返回 `{activeSource, items}`，`activeSource` 取值 `database` / `env` / `none` |
| POST | `/api/system/models` | 新增，返回保存后的视图对象 |
| PUT | `/api/system/models/{id}` | 修改，`apiKey` 为空表示不改 |
| DELETE | `/api/system/models/{id}` | 删除 |
| POST | `/api/system/models/{id}/default` | 设为默认 |
| PUT | `/api/system/models/{id}/toggle` | query 参数 `enabled` |
| POST | `/api/system/models/test` | body 传 `{baseUrl, apiKey, model, timeoutSeconds}`，**不落库** |

**`activeSource` 判定**：
- `modelConfigService.active() != null` → `database`
- 否则 `props.getApiKey()` 非空 → `env`
- 否则 → `none`

### 6.3 视图对象（绝不返回实体）

```json
{
  "id": 1,
  "name": "DeepSeek 主力模型",
  "provider": "openai-compatible",
  "baseUrl": "https://api.deepseek.com/v1",
  "hasKey": true,
  "apiKeyMasked": "sk-****3f2a",
  "chatModel": "deepseek-chat",
  "reasonerModel": "deepseek-reasoner",
  "timeoutSeconds": 60,
  "enabled": true,
  "isDefault": true,
  "remark": "官方 OpenAI 兼容接口",
  "lastTestAt": "2026-11-24T15:40:00",
  "lastTestOk": true,
  "lastTestMs": 820
}
```

`apiKeyMasked` 由 `KeyCipher.decrypt` 后 `maskKey` 得到；**解密失败（换过主密钥）时返回 `"****"` 且 `hasKey=true`**，界面提示"密钥需重新填写"，不要让接口 500。

### 6.4 保存时的校验

- `name`、`baseUrl`、`chatModel` 三者不能为空 → 400
- `baseUrl` 必须以 `http://` 或 `https://` 开头 → 400
- `timeoutSeconds` 缺省 60，范围 5–300
- 新增时 `apiKey` 允许为空（先存配置后填 key）

---

## 7. 前端

### 7.1 `web/src/api/index.js` 追加

```js
export const getModelProviders = () => http.get('/system/models').then(r => r.data)
export const createModelProvider = (b) => http.post('/system/models', b).then(r => r.data)
export const updateModelProvider = (id, b) => http.put(`/system/models/${id}`, b).then(r => r.data)
export const deleteModelProvider = (id) => http.delete(`/system/models/${id}`).then(r => r.data)
export const setDefaultModel = (id) => http.post(`/system/models/${id}/default`).then(r => r.data)
export const toggleModel = (id, enabled) => http.put(`/system/models/${id}/toggle`, null, { params: { enabled } }).then(r => r.data)
export const testModel = (b) => http.post('/system/models/test', b).then(r => r.data)
```

### 7.2 新建 `web/src/views/ModelConfig.vue`

**顶部**：
- 标题「模型配置」+ 一行说明「核心合规判定不依赖大模型；此处配置影响政策拆解、归因分析与对话助手」
- 一条状态提示（`el-alert`）：
  - `database`：「当前生效：{name}（界面配置）」
  - `env`：「当前生效：环境变量（未在界面启用任何配置）」，type=warning
  - `none`：「未配置任何模型，AI 功能将走确定性降级」
- 右侧「+ 新增服务商」按钮

**卡片网格**：3 列（`display:grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap:16px`）

每张卡片：
- 标题行：名称 + 默认徽章（`el-tag` 深色）+ 启用状态圆点
- Base URL（单行省略，`title` 属性放全文）
- 模型行：`对话 {chatModel}`、`推理 {reasonerModel}`（没有则不显示）
- 密钥行：`已配置 sk-****3f2a` 或 `未配置`（红色）
- 上次测试：`✓ 820ms` / `✗ 失败`（没有则显示「未测试」）
- 操作按钮：编辑 / 设为默认（已是默认则禁用）/ 启用或停用 / 删除（`ElMessageBox.confirm`）

**编辑弹窗**（新增和编辑共用）：
- 名称
- Base URL，placeholder `https://api.deepseek.com/v1`，底部小字提示「填到 /v1 为止，不要带 /chat/completions」
- API Key：`type="password"` `show-password`；编辑态 placeholder 显示 `已配置 sk-****3f2a，留空表示不修改`
- 对话模型，placeholder `deepseek-chat`
- 推理模型（可空），placeholder `deepseek-reasoner`
- 超时秒数，`el-input-number` 5–300
- 备注
- 底部：左侧「测试连接」按钮，右侧「取消 / 保存」
- 测试结果内联显示在按钮旁边：成功绿色 `连接成功 · 820ms · deepseek-chat`，失败红色 `连接失败：401 Unauthorized`
- **测试用表单当前值**，允许未保存先测

**交互**：
- 保存成功后刷新列表并关闭弹窗
- 删除默认配置后列表照常刷新，顶部提示会自动变成「环境变量」或「未配置」

### 7.3 菜单与路由

1. `web/src/App.vue` 的 `groups` 中，「系统管理」下追加：
   `{ path: '/system/models', name: '模型配置', icon: 'M4 7h16M4 12h16M4 17h10M17 15l3 3-3 3' }`
2. `web/src/main.js`：`import ModelConfig from './views/ModelConfig.vue'`，路由数组加 `{ path: '/system/models', component: ModelConfig }`
3. `app/.../system/SystemCatalog.java`：「系统管理」组追加 `new Item("/system/models", "模型配置")`

三处都要加，缺一处表现为"菜单不显示"或"角色权限页里勾不到"。

---

## 8. 兼容与降级（必须成立）

| 场景 | 期望行为 |
|---|---|
| 界面没配（升级上来的老环境，只有 env） | 走 `app.llm.*`，行为与现在完全一致 |
| 界面配了但 key 为空 | 视为未生效，回退 env |
| 界面配了且启用了 | 优先用 DB，忽略 env |
| DB 里 key 解密失败 | 回退 env，列表接口 `apiKeyMasked="****"` 提示重填，不报错 |
| 模型调用失败 | 保持现有 `demoFallback` 行为，返回 `[LLM_UNAVAILABLE]` 串 |

---

## 9. 验收（逐条可执行）

```bash
# 1. 管理员（林衡 id=1）看列表：应有 1 条初始配置，hasKey=false
curl -s http://localhost:8080/api/system/models -H 'X-User-Id: 1'

# 2. 非管理员（周宁 id=2）访问：必须 403
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8080/api/system/models -H 'X-User-Id: 2'

# 3. 填入密钥
curl -s -X PUT http://localhost:8080/api/system/models/1 \
  -H 'Content-Type: application/json' -H 'X-User-Id: 1' \
  -d '{"name":"DeepSeek 主力模型","baseUrl":"https://api.deepseek.com/v1","apiKey":"sk-真实key","chatModel":"deepseek-chat","reasonerModel":"deepseek-reasoner","timeoutSeconds":60,"enabled":true,"remark":"官方接口"}'

# 4. 再查列表：hasKey=true，apiKeyMasked 形如 sk-****abcd，且响应体里搜不到真实 key
curl -s http://localhost:8080/api/system/models -H 'X-User-Id: 1' | grep -c 'sk-真实key'   # 必须是 0

# 5. 测试连接（不落库）
curl -s -X POST http://localhost:8080/api/system/models/test \
  -H 'Content-Type: application/json' -H 'X-User-Id: 1' \
  -d '{"baseUrl":"https://api.deepseek.com/v1","apiKey":"sk-真实key","model":"deepseek-chat","timeoutSeconds":20}'

# 6. 用上：问答应走 deepseek 而不是降级
curl -s -X POST http://localhost:8080/api/agent/chat \
  -H 'Content-Type: application/json' -d '{"question":"评估报告能用多久"}' | grep -o '"mode":"[^"]*"'

# 7. 库里必须是密文（不能看到 sk- 原文）
#    mysql> SELECT id, LEFT(api_key, 24) FROM sys_model_provider;
#    期望形如 v1:xxxxxxxxxx:yyyyyyyy
```

前端手工验收：
1. admin 登录 → 系统管理下出现「模型配置」，officer/lease 登录看不到
2. 卡片显示初始 DeepSeek，状态「未配置密钥」
3. 编辑 → 填 key → 测试连接 → 绿色成功提示
4. 保存 → 卡片显示 `已配置 sk-****xxxx`，刷新页面仍是脱敏值
5. 停用该配置 → 顶部提示变为「环境变量」或「未配置」，问答回到降级模式
6. 重新启用并设为默认 → 问答恢复 deepseek
7. 新增第二条（随便填个错误的 baseUrl）→ 测试连接给出失败原因，不影响已有默认

---

## 10. 交付物清单

**新增 8 个**

```
app/src/main/resources/db/migration/V10__model_provider.sql
llm-module/src/main/java/com/pcmvp/llm/ModelProvider.java
llm-module/src/main/java/com/pcmvp/llm/ModelProviderMapper.java
llm-module/src/main/java/com/pcmvp/llm/ModelConfigService.java
llm-module/src/main/java/com/pcmvp/llm/KeyCipher.java
app/src/main/java/com/pcmvp/system/controller/ModelConfigController.java
web/src/views/ModelConfig.vue
```

（第 8 个是 `KeyCipher` 与 `ModelConfigService` 内部的 `test` 逻辑，若拆成独立类也可，但不要新增外部依赖。）

**修改 4 个**

```
llm-module/src/main/java/com/pcmvp/llm/DeepSeekClient.java   # 动态配置 + 补超时 + 绝对 URI
app/src/main/java/com/pcmvp/system/SystemCatalog.java        # 菜单目录加一项
web/src/App.vue                                              # 侧边菜单加一项
web/src/main.js                                              # 路由加一项
web/src/api/index.js                                         # 7 个方法
```

**完成后请报告**：改动文件清单、验收 7 条 curl 的实测输出（第 2 条 403、第 4 条 grep 为 0、第 7 条密文截断值）、前端 7 条是否手工验过。
