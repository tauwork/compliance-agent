# 实现任务：对话助手历史会话（按用户隔离）

> 这是一份可直接执行的实现任务书。读完即可动手，不需要再探索代码库。
> 预期交付：一个能切换用户、刷新不丢、可以点开历史继续追问的对话助手。

---

## 0. 硬性约束（先看这段）

1. **只改本文档列出的 10 个文件**，不做文档之外的重构、不改包名、不挪类。
2. **不引入任何新依赖**。不装 Spring Security、不加向量库、不动 pom.xml。
3. **不动** `policy / rule / audit / remediation` 四个模块的任何代码，不改判定逻辑。
4. **不动** `application.yml`、`PolicyComplianceApplication.java`（`@MapperScan` 已包含 `com.pcmvp.agent.mapper`）。
5. 代码风格跟随现有代码：4 空格缩进、Lombok、中文简要注释、不写单元测试（项目当前零测试，保持一致）。
6. 只做"历史会话"，不做流式、不做工具调用、不做消息重新生成/编辑/导出。

---

## 1. 项目事实（已核实，不用重新调查）

**路径**：`D:/project/complicance-agent`

**技术栈**：Spring Boot 3 + Java 21 + MyBatis-Plus 3.5.7 + Flyway + MySQL；前端 Vue 3 + Element Plus + Vite。

**启动方式**：
- 后端：`mvn -pl app -am spring-boot:run`（端口 8080，Flyway 自动执行迁移）
- 前端：`cd web && npm run dev`（端口 5173，`/api` 已代理到 8080）

**关键既有代码**：

| 位置 | 现状 |
|---|---|
| `agent-module/.../controller/AgentController.java` | `/api/agent` 下 4 个端点；`chat` 接收 `Map<String,String>`，只有 `question` |
| `agent-module/.../service/ChatService.java` | `chat(String question)` 完全无状态；`recall()` 关键词召回条款 LIMIT 5，`recallQa()` 召回问答 LIMIT 3 |
| `llm-module/.../DeepSeekClient.java` | `chat(purpose, system, user)` 返回文本；未配置或失败返回以 `[LLM_UNAVAILABLE]` 开头的串；`mask(String)` 是 static 方法，可外部调用 |
| `web/src/api/index.js` | `export const chat = (question) => http.post('/agent/chat', { question }).then(r => r.data)` |
| `web/src/api/index.js` | axios 拦截器已自动加 `X-User-Id`（取自 `localStorage['pcm-user-id']`，缺省 `'1'`） |
| `web/src/App.vue` | 顶栏已有用户切换器，`switchUser()` 内部只调 `setCurrentUser()`（更新 `session.user` 和 localStorage），**不会重新挂载路由组件** |
| `sys_user` 表 | 字段 `id, username, display_name, role_id, enabled`；种子用户 lin=1、zhou=2、chen=3 |
| 迁移目录 | `app/src/main/resources/db/migration/`，最新是 `V8__system_access.sql`，本次新建 `V9` |
| 全局异常处理 | **不存在** `@ControllerAdvice`。需要 404 时直接用 `ResponseStatusException` |

**实体写法参照** `agent-module/.../domain/AgentAnalysis.java`：`@Getter @Setter @NoArgsConstructor @TableName("xxx")`，主键 `@TableId(type = IdType.AUTO)`，时间字段 `LocalDateTime`。

---

## 2. 数据层

### 2.1 新建 `app/src/main/resources/db/migration/V9__agent_chat.sql`

```sql
-- 对话助手历史会话（按用户隔离）。会话两级：conversation 归属用户，message 归属会话。
CREATE TABLE agent_conversation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL COMMENT '所属用户（sys_user.id）',
  title VARCHAR(64) NOT NULL DEFAULT '新对话' COMMENT '取首条提问前20字',
  message_count INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  KEY idx_user_time (user_id, deleted, updated_at),
  KEY idx_user_id (user_id, id)
) COMMENT '对话会话';

CREATE TABLE agent_message (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  conversation_id BIGINT NOT NULL,
  role VARCHAR(16) NOT NULL COMMENT 'user / assistant',
  content MEDIUMTEXT NOT NULL,
  sources TEXT COMMENT '依据条款 JSON 快照',
  mode VARCHAR(16) COMMENT 'deepseek / demo-fallback',
  latency_ms INT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_conv (conversation_id, id)
) COMMENT '对话消息';
```

### 2.2 实体（两个，放 `com.pcmvp.agent.domain`）

`AgentConversation`：`id / userId / title / messageCount / createdAt / updatedAt / deleted`
`AgentMessage`：`id / conversationId / role / content / sources / mode / latencyMs / createdAt`

注意：
- `deleted` 用 `Integer`，**不要加 `@TableLogic`**（避免全局逻辑删除影响其他查询），全部手动过滤 `deleted = 0`。
- `sources` 存 JSON 字符串（TEXT 列），不要用 JSON 列 + TypeHandler。
- 不要给 `createdAt/updatedAt` 写自动填充，交给数据库默认值；插入时字段留 null 即可。

### 2.3 Mapper（两个，放 `com.pcmvp.agent.mapper`）

```java
@Mapper
public interface AgentConversationMapper extends BaseMapper<AgentConversation> {}
@Mapper
public interface AgentMessageMapper extends BaseMapper<AgentMessage> {}
```

---

## 3. 服务层

### 3.1 新建 `com.pcmvp.agent.service.ChatHistoryService`

方法契约（实现自由，语义必须一致）：

| 方法 | 行为 |
|---|---|
| `AgentConversation create(Long userId, String firstQuestion)` | 新建会话，`title` = 首问去换行后的前 20 字（不足则原样），插入后返回（含自增 id） |
| `AgentConversation owned(Long userId, Long conversationId)` | 按 `id + userId + deleted=0` 查；**查不到返回 null** |
| `List<AgentConversation> list(Long userId, int limit)` | `user_id=? AND deleted=0`，按 `updated_at DESC, id DESC`，取 limit 条 |
| `List<AgentMessage> messages(Long conversationId)` | 按 `id ASC` 全量 |
| `AgentMessage addUser(Long conversationId, String content)` | 插 `role='user'`，并把会话 `message_count+1`、`updated_at=NOW()` |
| `AgentMessage addAssistant(Long conversationId, String content, String sourcesJson, String mode, int latencyMs)` | 插 `role='assistant'`，同样 `message_count+1` |
| `List<AgentMessage> recent(Long conversationId, int turns)` | 取最近 `turns*2` 条（按 id 倒序取，再反转为正序），用于拼上下文 |
| `boolean rename(Long userId, Long conversationId, String title)` | title 为空直接返回 false；否则仅更新本人会话 |
| `boolean delete(Long userId, Long conversationId)` | 软删：`deleted=1` |

`message_count` 用 `UpdateWrapper` 的 `setSql("message_count = message_count + 1")` 增量更新，不要先查后写（会丢更新）。

### 3.2 改造 `ChatService`

**签名改为**：

```java
public Map<String, Object> chat(Long userId, Long conversationId, String question)
```

**执行顺序（严格按此顺序，顺序错了上下文会串）**：

1. `question` 去空白；为空直接返回 `{answer: "请输入问题", sources: []}`。
2. 若 `conversationId != null`：`conv = history.owned(userId, conversationId)`；为 null 则 `throw new ResponseStatusException(HttpStatus.NOT_FOUND)`。
   若为 null（新会话）：`conv = history.create(userId, question)`。
3. **先取历史再插入本轮**：`List<AgentMessage> past = history.recent(conv.getId(), 6)`（此时不含本轮）。
4. `history.addUser(conv.getId(), question)`。
5. 召回条款：沿用现有 `recall` / `recallQa`。**改进一点**：若有历史，召回关键词用「最近一条 user 问题 + 当前问题」拼接后再召回，否则追问"那需要评估吗"什么都匹配不到。
6. 拼上下文：
   - 历史部分：按时间正序，格式 `历史：角色：内容`，**每条内容都过一遍 `DeepSeekClient.mask(...)`**（历史里的回答可能带手机号，不能绕过脱敏）。
   - 历史字符总预算 6000，从最新往回累加，超了丢弃最早的。
   - 条款部分：保持现有 `ctx` 拼法不变。
7. 调 `llm.chat("chat", system, prompt)`。`system` 在原提示词末尾追加一句："结合对话历史理解用户指代；仍只依据给出的条款回答，不得编造。"
8. 降级逻辑保持不变：返回以 `[LLM_UNAVAILABLE]` 开头或异常 → 用条款原文作答，`mode = "demo-fallback"`。
9. `history.addAssistant(...)` 落库（降级也落库），把 `sources` 用 Jackson 序列化成字符串存 `sources` 列，`mode` 一并存，`latencyMs` 记 LLM 耗时。
10. 返回体在原有 `question / answer / sources / mode` 基础上**追加** `conversationId`、`messageId`。

**注意**：`ChatService.chat` 不要加 `@Transactional` 包住整个方法——中间有 LLM 网络调用，会长时间占用连接。落库各自独立即可。

### 3.3 构造器注入

`ChatService` 新增依赖 `ChatHistoryService`，沿用现有"构造器注入 + final 字段"风格。

---

## 4. 接口层：改造 `AgentController`

### 4.1 改造 chat

```java
@PostMapping("/chat")
public Map<String, Object> chat(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                @RequestBody Map<String, Object> body)
```

- `body` 从 `Map<String,String>` 改为 `Map<String,Object>`（要读 Long 型的 `conversationId`）。
- `uid = userId == null ? 1L : userId`。
- `conversationId`：`body.get("conversationId")` 为 null 或空串时传 null，否则 `Long.valueOf(x.toString())`；解析失败按 null 处理（当成新会话）。
- `question`：`body.get("question")` 转字符串，null 转 `""`。

### 4.2 新增 4 个端点

| 方法 | 路径 | 入参 | 返回 |
|---|---|---|---|
| GET | `/conversations` | header `X-User-Id` | `List<AgentConversation>`（最多 20 条） |
| GET | `/conversations/{id}/messages` | header | `List<AgentMessage>` |
| PATCH | `/conversations/{id}` | body `{title}` | `{ok: true}` 或 404 |
| DELETE | `/conversations/{id}` | header | `{ok: true}` 或 404 |

**越权处理**：所有按 id 的操作先 `history.owned(uid, id)`，为 null 一律 `throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在")`。
**不要返回 403**——403 会暴露"这条记录存在但不属于你"。

`userId` 全部从 header 取，**绝不从 body 或 path 里取**。

---

## 5. 前端

### 5.1 `web/src/api/index.js`

保留原有 `chat` 的兼容签名（第二参可选）：

```js
export const chat = (question, conversationId) =>
  http.post('/agent/chat', { question, conversationId }).then(r => r.data)
export const getConversations = () => http.get('/agent/conversations').then(r => r.data)
export const getMessages = (id) => http.get(`/agent/conversations/${id}/messages`).then(r => r.data)
export const renameConversation = (id, title) => http.patch(`/agent/conversations/${id}`, { title }).then(r => r.data)
export const deleteConversation = (id) => http.delete(`/agent/conversations/${id}`).then(r => r.data)
```

### 5.2 重写 `web/src/views/Assistant.vue` 为左右布局

**布局**：左栏固定 200px，右栏自适应（整体最大宽度可放到 1100px）。

**左栏**：
- 顶部「+ 新建对话」按钮
- 会话列表：标题（单行省略号）+ 相对时间（今天显示 `HH:mm`，昨天显示「昨天」，更早显示 `MM-DD`）+ 条数
- 当前会话高亮（浅灰底）
- hover 显示删除图标，点击 `ElMessageBox.confirm` 后删除；删除当前会话后自动切到列表第一条或空状态
- 空列表显示「暂无历史对话」

**右栏**：
- 顶部一行：当前会话标题 + 右侧「当前用户：{session.user.displayName}」
- 消息区：沿用现有气泡样式（user 右对齐深蓝底、assistant 左对齐白底），保留 `sources` 依据条款块和 `mode` 标注
- 无消息时显示欢迎语 + 现有 4 个快捷问题按钮（点击即提问）
- 底部输入框 + 发送按钮，回车发送

**交互逻辑**：
- `onMounted` 加载会话列表；若有会话，默认选中第一条并加载消息
- 点会话 → `getMessages` 覆盖消息区
- 发送 → 若 `activeId` 为空先由后端建会话；请求成功后 push 用户消息和回答，然后**刷新会话列表**（标题可能刚生成、时间变了）
- 发送中 `loading`，禁用发送按钮，显示「思考中…」
- **`watch(() => session.user?.id)`**：用户切换后清空当前会话、重新拉列表。这条不能省——`App.vue` 的 `switchUser()` 不会重挂组件，不 watch 就会看到上一个人的记录。

**样式**：沿用文件里已有的 scoped 样式变量与配色（`#0A1B33`、`#E6F1FB`、`#2C75B8`、`#e4e9f1`），不要换主题色。

---

## 6. 明确不做

- 不做流式输出、不做打字机效果
- 不做消息编辑 / 重新生成 / 导出
- 不做会话搜索、分组、置顶
- 不做软删恢复
- 不改 `recall` 的 LIKE 检索方式（不上向量库）
- 不改任何现有表结构
- 不在 `ChatService` 外层加事务

---

## 7. 验收（逐条可执行）

后端起好后执行：

```bash
# 1. 用户1（林衡）提问，应返回 conversationId 和 messageId
curl -s -X POST http://localhost:8080/api/agent/chat \
  -H 'Content-Type: application/json' -H 'X-User-Id: 1' \
  -d '{"question":"资产转让什么情况下可以不进场交易？"}'

# 2. 用户2（周宁）查列表，应该看不到用户1的会话
curl -s http://localhost:8080/api/agent/conversations -H 'X-User-Id: 2'

# 3. 用户2 越权读用户1 的会话，HTTP 状态必须是 404
curl -s -o /dev/null -w '%{http_code}\n' \
  http://localhost:8080/api/agent/conversations/1/messages -H 'X-User-Id: 2'

# 4. 用户1 带 conversationId 追问，回答应能接上文（不再回"未检索到相关条款"）
curl -s -X POST http://localhost:8080/api/agent/chat \
  -H 'Content-Type: application/json' -H 'X-User-Id: 1' \
  -d '{"question":"那它需要评估吗？","conversationId":1}'

# 5. 带同一个 conversationId 再查消息，应有 4 条（2 问 2 答）
curl -s http://localhost:8080/api/agent/conversations/1/messages -H 'X-User-Id: 1'
```

前端手工验收：
1. 用林衡提问两次 → 左上出现一条会话，标题是首问前 20 字
2. 点「新建对话」再问 → 列表变两条
3. F5 刷新 → 列表和消息都还在
4. 顶栏切到周宁 → 列表为空（或只有周宁自己的），看不到林衡的记录
5. 切回林衡 → 记录恢复，点开能继续追问
6. 删除会话 → 列表少一条，刷新后仍不在

---

## 8. 交付物清单

**新增 6 个**

```
app/src/main/resources/db/migration/V9__agent_chat.sql
agent-module/src/main/java/com/pcmvp/agent/domain/AgentConversation.java
agent-module/src/main/java/com/pcmvp/agent/domain/AgentMessage.java
agent-module/src/main/java/com/pcmvp/agent/mapper/AgentConversationMapper.java
agent-module/src/main/java/com/pcmvp/agent/mapper/AgentMessageMapper.java
agent-module/src/main/java/com/pcmvp/agent/service/ChatHistoryService.java
```

**修改 4 个**

```
agent-module/src/main/java/com/pcmvp/agent/service/ChatService.java     # 签名 + 历史上下文 + 落库
agent-module/src/main/java/com/pcmvp/agent/controller/AgentController.java  # chat 取 header + 4 个新端点
web/src/api/index.js                                                    # 5 个方法
web/src/views/Assistant.vue                                             # 左右布局
```

**完成后请报告**：改了哪些文件、每个文件做了什么、验收 5 条 curl 的实测输出、前端是否手工验过第 4/5 条（用户切换）。
