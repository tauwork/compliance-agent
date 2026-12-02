# 检索层 POC 方案（B 阶段）

> 前置：A 阶段（MySQL → PostgreSQL）已完成并通过 parity。
> 本文档描述 B 阶段检索层升级的**落地形态**，所有决策已收敛，标注「待确认」的除外。
> 与 `整体迁PG实施方案.md` 并列，不替代它。

---

## 0. 已锁定的决策

| #   | 决策                            | 说明                                                |
| --- | ------------------------------- | --------------------------------------------------- |
| D1  | serving 用 TEI 两个容器         | `embed` + `rerank`，模型走 volume，`--pooling cls`  |
| D2  | 语义通道失败 → 空候选 + warn    | 不抛异常，问答降级到纯词面，不返回 500              |
| D3  | embedding = `bge-large-zh-v1.5` | 1024 维，512 token，query 侧必须加指令前缀          |
| D4  | rerank = `bge-reranker-v2-m3`   | 候选池 Top10–20，由实验定 K                         |
| D5  | 嵌入专用切分                    | 1 chunk → N 条 embedding，**检索单元仍是 chunk**    |
| D6  | 切分参数不写死                  | 从模型 `max_tokens` 推导，`splitter_ver` 参与任务键 |
| D7  | embedding / rerank 模型页面可选 | 复用 `sys_model_provider`，按 `model_type` 隔离     |
| D8  | 向量存 PostgreSQL               | **pgvector + HNSW**，不用应用层暴力余弦（见 §1.7）  |

---

## 1. 基础设施变更：pgvector

> 这一节是 A 阶段没有、B 阶段必须新增的内容。
> A 阶段的约束是「stock `postgres:16`，不建任何扩展」——那个约束服务于 **parity**（证明迁移前后行为一致）。
> B 阶段的目标是**新能力**，所以约束必须显式变更，不能默认延续。

### 1.1 镜像

```yaml
# docker-compose.yml
services:
  postgres:
    # A 阶段: image: postgres:16
    image: pgvector/pgvector:pg16      # 基于官方 postgres:16，只多一个扩展
```

| 事项     | 结论                                                                            |
| -------- | ------------------------------------------------------------------------------- |
| 基础镜像 | `pgvector/pgvector` 的 `pg16` 变体，与现有 `postgres:16` 同主版本               |
| 数据卷   | **不需要 dump/restore**，同主版本、同 on-disk 格式，现有 `pcm-pg-data` 直接可用 |
| 打 tag   | 生产必须钉到具体版本 tag（如 `0.8.x-pg16`），不用浮动的 `pg16`                  |
| 校验方式 | `docker manifest inspect <tag>` 确认存在后再写入 compose                        |

### 1.2 扩展安装

独立一条迁移，**必须排在所有依赖 `vector` 类型的迁移之前**：

```sql
-- V18__pgvector.sql
CREATE EXTENSION IF NOT EXISTS vector;
```

三点说明：

1. `CREATE EXTENSION` 是事务性的，可以放在 Flyway 迁移里；
2. `IF NOT EXISTS` 让重复执行失败变静默，但**不能掩盖扩展文件缺失**——文件缺失时仍然报错（`could not open extension control file`），这正是我们要的失败方式：迁移阶段就炸，而不是运行期才炸；
3. 托管 PG（RDS / 阿里云）通常需要超级用户或扩展白名单，将来换托管要单独确认这一点。

### 1.3 版本下限

| 能力                                               | 最低版本  | 是否必需     |
| -------------------------------------------------- | --------- | ------------ |
| `vector` 类型 + `hnsw` 索引 AM                     | 0.5.0     | **必需**     |
| `halfvec`（半精度，省一半存储）                    | 0.7.0     | 可选         |
| `hnsw.iterative_scan`（过滤场景下的 ANN 召回补偿） | **0.8.0** | **强烈建议** |

为什么 `iterative_scan` 值得单独提：我们的查询天然带过滤条件（`model_id`、`dim`、`enabled`、`policy_id`）。HNSW 是「先走图、后过滤」，过滤条件一多，`LIMIT k` 的候选可能大量被过滤掉，导致**返回条数不足且没有报错**。0.8 的 `iterative_scan` 就是解决这个的。

启动时自检：

```sql
SELECT extversion FROM pg_extension WHERE extname = 'vector';
```

### 1.4 启动自检与降级

```text
启动
  → 查 pg_extension
      有 vector 且 >= 0.8  → 语义通道可用
      有 vector 但 < 0.8   → 可用，但记 warn：过滤场景召回可能不足
      没有 vector          → 语义通道标记 unavailable，记 warn，服务正常启动
```

**不因为扩展缺失而启动失败。** 这与 D2 是同一条原则：语义通道是可降级的能力，不是启动前置条件。

### 1.5 回滚语义（重要）

```text
可以回滚的：SEARCH_SEMANTIC_ENABLED=false      → 立即回到纯词面
不能回滚的：把镜像换回 postgres:16
```

原因：`DROP EXTENSION vector` 会连带删掉 `vector` 列和依赖索引，等价于一次 schema 回滚。所以：

> **镜像切换在实践上是单向的；回滚手段是 feature flag，不是镜像。**

这条要写进上线清单，避免有人以为「改一行 compose 就回去了」。

### 1.6 A 阶段产物需要复验

换镜像等于换二进制。虽然同主版本、数据兼容，仍应重跑：

1. 60 题 parity（`docs/_drafts/eval/run_eval.py`，分钟级）；
2. 一次 `pg_dump` → 新库 restore，确认备份链路没坏（扩展要跟着装）。

### 1.7 为什么不用应用层暴力余弦

早期讨论里出现过「35 条放内存暴力算」的方案，已撤回。理由与当前数据量无关：

|        | 应用层暴力余弦              | pgvector + HNSW         |
| ------ | --------------------------- | ----------------------- |
| 存储   | 进程内存 / 自建文件         | 数据库，与 chunk 同事务 |
| 增长   | 需自己设计分片、加载、失效  | 加行即可                |
| 一致性 | 需自己处理 chunk 删除/更新  | `ON DELETE CASCADE`     |
| 并发   | 吃应用 CPU，与 LLM 调用抢核 | 吃 DB CPU，可独立扩     |
| 换模型 | 需自己管多份向量            | `model_id` 一列         |

「现在只有 353 条」不是设计依据。**结构按会增长设计，实现按当前规模跑。**

### 1.8 镜像获取前置检查

B 阶段一共要拉三个新镜像：

| 镜像                                  | 来源       | 风险                                           |
| ------------------------------------- | ---------- | ---------------------------------------------- |
| `pgvector/pgvector:pg16`              | Docker Hub | 本机直连 `registry-1.docker.io` **已实测超时** |
| `text-embeddings-inference`（embed）  | `ghcr.io`  | 国内网络经常不可达                             |
| `text-embeddings-inference`（rerank） | `ghcr.io`  | 同上                                           |

本机 Docker 已配了镜像加速（`docker.m.daocloud.io`、`docker.1ms.run`），但**加速只对 `docker pull` 生效，`docker manifest inspect` 不走加速**——所以「manifest 查询超时」不代表「pull 一定失败」，必须实际 `docker pull` 验证。

预检清单（改 compose 之前完成）：

```text
1. docker pull pgvector/pgvector:pg16                 → 成功才改 compose
2. docker pull ghcr.io/huggingface/text-embeddings-inference:cpu-1.8
3. 模型权重 bge-large-zh-v1.5 / bge-reranker-v2-m3
   → 从 ModelScope 下载，放宿主目录，挂 volume；不依赖运行时联网
```

如果 `ghcr.io` 不可达，备选：在可联网机器上 `docker save` → 拷贝 → `docker load`，或改用内网镜像仓库。**这三件事必须先验证，否则方案会在第一步卡住。**

---

## 2. 存储层

### 2.1 `policy_chunk` 增加词面索引列

```sql
ALTER TABLE policy_chunk
  ADD COLUMN search_text TEXT,
  ADD COLUMN search_vector tsvector
    GENERATED ALWAYS AS (to_tsvector('simple', coalesce(search_text, ''))) STORED;

CREATE INDEX idx_chunk_fts ON policy_chunk USING GIN (search_vector);
```

| 列              | 谁写                                                  | 用途                   |
| --------------- | ----------------------------------------------------- | ---------------------- |
| `content`       | 业务代码                                              | 展示、BM25F 打分、审计 |
| `search_text`   | Java（`ChunkIndexer`，jieba 全模式 + 过滤标点停用词） | 只喂给 `to_tsvector`   |
| `search_vector` | PG 生成列                                             | GIN 索引、`@@` 匹配    |

`search_text` **只负责召回，不参与打分**；打分用原始 `content`。

### 2.2 `policy_chunk_embedding`

```sql
CREATE TABLE policy_chunk_embedding (
  id           BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  chunk_id     BIGINT NOT NULL REFERENCES policy_chunk(id) ON DELETE CASCADE,
  part_no      INT NOT NULL,                -- 1..N，嵌入专用切分的段号
  model_id     BIGINT NOT NULL,             -- sys_model_provider.id
  dim          SMALLINT NOT NULL,           -- 冗余存储，供部分索引与过滤使用
  splitter_ver VARCHAR(32) NOT NULL,        -- "v1:512"
  embed_text   TEXT NOT NULL,               -- 实际送编码的文本，审计/重算用
  content_hash CHAR(64) NOT NULL,           -- embed_text 的 SHA-256
  embedding    vector NOT NULL,             -- 不锁维度
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (chunk_id, part_no, model_id)
);

CREATE INDEX idx_pce_chunk ON policy_chunk_embedding (chunk_id, model_id);
```

设计要点：

1. **`embedding` 不写维度**（`vector` 而非 `vector(1024)`）。维度在部分索引里表达，这样一个表能同时容纳不同维度的模型。
2. **`model_id` 进唯一键**：两个模型的向量可以共存，A/B 对比不互相覆盖。
3. **`content_hash`**：内容没变就不重嵌；变了的才入队。
4. **`splitter_ver`**：换模型导致 `max_tokens` 变化时，旧 part 自动识别为过期。

### 2.3 索引：按维度建部分表达式索引

```sql
CREATE INDEX idx_pce_hnsw_1024
  ON policy_chunk_embedding
  USING hnsw ((embedding::vector(1024)) vector_cosine_ops)
  WITH (m = 16, ef_construction = 200)
  WHERE dim = 1024;

-- 将来接入 768 维模型时，只加一条，不改表
-- CREATE INDEX idx_pce_hnsw_768 ON policy_chunk_embedding
--   USING hnsw ((embedding::vector(768)) vector_cosine_ops) WHERE dim = 768;
```

三件事必须同时成立，索引才会被使用：

| 条件                                                 | 写错的表现                          |
| ---------------------------------------------------- | ----------------------------------- |
| 查询里 `WHERE dim = 1024` 存在                       | 不满足部分索引谓词 → 全表扫         |
| 距离表达式是 `embedding::vector(1024) <=> ...`       | cast 不一致 → 表达式不匹配 → 全表扫 |
| 操作符与 opclass 对应（`<=>` ↔ `vector_cosine_ops`） | 用 `<->` 就查不到这个索引           |

**这三条不满足都不会报错，只会静默变慢。** 所以每条语义查询上线前必须 `EXPLAIN` 确认出现 `Index Scan using idx_pce_hnsw_1024`。

`m` / `ef_construction` 进配置，不写死在迁移里；`ef_search` 是会话参数：

```sql
SET hnsw.ef_search = 200;                          -- 必须 >= 期望返回条数
SET hnsw.iterative_scan = relaxed_order;           -- ≥ 0.8，过滤场景
```

### 2.4 查询与聚合

检索单元是 chunk，编码单元是 part，所以要先按 part 找近邻，再按 chunk 聚合取最小距离：

```sql
WITH top_parts AS (
  SELECT e.chunk_id,
         (e.embedding::vector(1024) <=> CAST(? AS vector)) AS dist
  FROM policy_chunk_embedding e
  WHERE e.dim = 1024
    AND e.model_id = ?
  ORDER BY (e.embedding::vector(1024) <=> CAST(? AS vector))
  LIMIT ?                                  -- k_parts
)
SELECT t.chunk_id, min(t.dist) AS dist
FROM top_parts t
JOIN policy_chunk c ON c.id = t.chunk_id
WHERE c.enabled
  AND c.unit_type IN ('clause','table','preamble','paragraph')
GROUP BY t.chunk_id
ORDER BY dist
LIMIT ?;                                   -- k_sem
```

两个必须的参数关系：

```text
k_parts = k_sem × ceil(p95(parts_per_chunk)) × 2      // 过采样系数
```

不做过采样会有两个症状：**返回条数不足**（一个 chunk 的多个 part 挤占了名额）、**好 chunk 被漏掉**。这两个都不报错。

`c.enabled` 的过滤放在 CTE 外还是内，要以 `EXPLAIN` 为准：

- 放外面：ANN 走索引，但过滤后可能条数不足 → 靠过采样 + `iterative_scan`；
- 放里面（`EXISTS` 子查询）：语义正确，但 planner 可能放弃 HNSW 改走顺序扫描。

**以实际执行计划为准，不以写法偏好为准。**

### 2.5 JDBC 侧

PgJDBC 不认识 `vector` 类型，不能直接 `setObject`。做法是**以字符串传参 + 显式 cast**：

```java
// 写入
jdbc.update("INSERT INTO policy_chunk_embedding(..., embedding) VALUES (..., CAST(? AS vector))",
            toPgVector(vec));   // "[0.0123,-0.0456,...]"

// 查询
// ... <=> CAST(? AS vector)   ← 与索引表达式保持一致
```

一次性验证：

```sql
SELECT '[1,2,3]'::vector <=> '[1,2,4]'::vector;   -- 应返回 0 附近的小数
```

### 2.6 容量估算（用于增长规划，不用于当前规模）

```text
vector(1024) float4 = 4 KB/行
HNSW 图额外开销约 1.1–1.3×
```

| chunk 数 | part 数（按 1.2 倍估） | 向量体积 | HNSW 索引 |
| -------: | ---------------------: | -------: | --------: |
|     1 万 |                 1.2 万 |    48 MB |    ~60 MB |
|    10 万 |                  12 万 |   480 MB |   ~600 MB |
|   100 万 |                 120 万 |   4.8 GB |     ~6 GB |

索引构建受 `maintenance_work_mem` 影响，百万级要单独安排窗口；届时改用 `CREATE INDEX CONCURRENTLY`（Flyway 需要脚本级 `executeInTransaction=false`，不能放在事务里）。

---

## 3. 写入链路

### 3.1 切分规则（参数来自模型配置）

```text
target_chars = max_tokens × 0.75        // 中文约 1 字 ≈ 1 token，留 25% 余量
overlap      = min(60, target_chars / 6)
splitter_ver = "v1:" + max_tokens
```

| 模型              | max_tokens | 目标段长 | 举例               |
| ----------------- | ---------: | -------: | ------------------ |
| bge-large-zh-v1.5 |        512 |      384 | 5989 字 → 约 18 段 |
| 未来的 8k 模型    |       8192 |     6144 | 5989 字 → 1 段     |
| 未来的 32k 模型   |      32000 |    24000 | 1 段               |

换模型时切分边界自动跟着变，不需要改代码。

### 3.2 边界优先级

```text
\n\n（段落）  >  。！？；  >  ，、  >  硬切
```

三条硬约束：

1. 不切断 `第X条`、`（一）`、数字（`100000 元`、`50%`）；
2. 不切断成对引号内容；
3. 仅当 `heading != content` 且 `heading` 长度 < 100 时，给每段拼上 `heading`。

第 3 条针对现有数据：29/35 条 `heading == content`，无条件拼接会造成重复。

### 3.3 任务表与补偿

```sql
CREATE TABLE embedding_job (
  id           BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
  chunk_id     BIGINT NOT NULL,
  model_id     BIGINT NOT NULL,
  splitter_ver VARCHAR(32) NOT NULL,
  content_hash CHAR(64) NOT NULL,
  status       VARCHAR(16) NOT NULL DEFAULT 'pending',  -- pending/running/done/failed
  attempts     INT NOT NULL DEFAULT 0,
  last_error   VARCHAR(512),
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (chunk_id, model_id, content_hash)
);
```

复用 V13 OCR 的「状态表 + 启动补偿」模式：

```text
chunk 更新 → 按新 splitter_ver 生成 parts → 逐段算 hash
           → 只对 hash 变化的 part_no 入队 → 超出新 N 的旧 part 删除

Worker   → 批量 32 段 → 失败重试 3 次（指数退避）
启动补偿 → running 超过 10 分钟置回 pending
```

**写入不阻塞**：嵌入失败不影响 chunk 落库，只降低语义通道覆盖率。

### 3.4 词面索引同步

```text
chunk insert/update
  → ChunkIndexer.buildSearchText(heading, clauseNo, content)
      jieba 全模式 → 过滤标点/停用词 → 空格 join
  → 写 search_text
  → PG 生成 search_vector → GIN 自动更新
```

词典变更会导致存量 `search_text` 过期，必须提供全量重建入口。验收条件之一就是**所有 enabled chunk 的 `search_text` 非空**——只要有写入点绕过 `ChunkIndexer`，那条 chunk 就永远召不回来，且不报错。

---

## 4. 查询链路

```text
question
  ├─ 结构通道   clause_no / doc_no 精确匹配                → TopK_struct
  ├─ 词面通道   jieba + 词典 → tsquery → GIN（`@@`）        → TopK_lex
  └─ 语义通道   前缀 + TEI /embed → HNSW（§2.4）            → TopK_sem
        ↓
     RRF 融合（只看名次）
        ↓
     特征计算（覆盖率 / 短语命中 / 字段命中 / 领域一致性）
        ↓
     rerank（Top10–20，TEI /rerank）
        ↓
     EvidenceGate → sources 或 拒答
```

### 4.1 通道契约

```java
interface RecallChannel {
    String name();                                  // lexical / semantic / structured
    List<Candidate> recall(SearchQuery q, int limit);   // 失败返回空列表，不抛异常
}

record Candidate(long chunkId, String channel, int rank, double rawScore) {}
```

**通道只产出候选和名次；特征与门禁在通道之外。**

这样加通道不用改门禁，关通道不影响门禁行为，门禁阈值可以在任意通道组合下复用。

### 4.2 RRF

```text
score(chunk) = Σ_channels 1 / (60 + rank_channel(chunk))
```

不比分数。原因：BM25F 无界、余弦 0–1、`ts_rank_cd` 又是另一个尺度，加权和需要标定，RRF 不需要。

### 4.3 语义通道的 query 侧前缀

```text
query   → "为这个句子生成表示以用于检索相关文章：" + question
passage → 原文，不加前缀
```

bge-zh 系列要求，**忘了加不会报错，只会静默掉几个点**。TEI 不会替你加，必须在 Java 侧拼。

### 4.4 精排

```text
输入：(question, heading + "\n" + content[:1024])
候选：Top10–20（K 由实验定）
调用：TEI /rerank
输出：relevance score
```

接入前先验证分数区间：TEI 返回 `[0,1]` 还是 logits，取决于模型与版本。落在 `[0,1]` 才能直接做门禁绝对阈值。

### 4.5 门禁

```text
reject if
     coverage < 0.67
 and phrase_hit == false
 and intent_term_unmatchable == true
 and (rerank_score < threshold)
```

先以 `shadow` 跑（只记录 `gate_reason`，不拦截），看分布后再 `on`。

**语义通道救不了拒答**：余弦永远返回「最像的那一条」，不会返回「没有」。所以拒答判定必须依赖词面与结构特征，不依赖向量分。

---

## 5. 模型管理：页面可选

### 5.1 表结构

```sql
ALTER TABLE sys_model_provider
  ADD COLUMN model_type  VARCHAR(16) NOT NULL DEFAULT 'LLM',  -- LLM/EMBEDDING/RERANKER
  ADD COLUMN model_name  VARCHAR(128),                        -- BAAI/bge-large-zh-v1.5
  ADD COLUMN dim         SMALLINT,                            -- 测试连接自动探测
  ADD COLUMN max_tokens  INT;                                 -- 决定切分粒度

CREATE UNIQUE INDEX uk_provider_default_per_type
  ON sys_model_provider (model_type) WHERE is_default AND enabled;
```

### 5.2 现有代码必须改的三处

| 位置                                | 现状                                     | 必须改成                                                                              |
| ----------------------------------- | ---------------------------------------- | ------------------------------------------------------------------------------------- |
| `ModelConfigService.setDefault` :98 | 无 where 清空**全部**默认                | 加 `.eq(ModelProvider::getModelType, 目标类型)`，否则设 embedding 默认会清掉 LLM 默认 |
| `ModelConfigService.active()` :51   | 只按 `enabled + isDefault + apiKey 非空` | 加 `model_type` 过滤；`apiKey 非空` 对本地 TEI 不成立，要按类型放宽                   |
| `ModelConfigService.list()` :44     | 全量返回                                 | 按 `model_type` 过滤，页面分 Tab                                                      |

第一条是功能性 bug 的来源，必须有回归测试。

### 5.3 页面

```text
Tab: 对话模型 / 向量模型 / 重排模型

列：名称 | 模型 | 维度 | 上下文 | 启用 | 默认 | 最近测试
操作：新增 | 测试连接 | 设为默认 | 停用

测试连接：
  LLM       → POST /v1/chat/completions（ping）
  EMBEDDING → POST /embed（一条样本）→ 读返回长度写回 dim
  RERANKER  → POST /rerank（一对样本）→ 读 score 区间
```

维度自动探测是硬要求：手填 `dim` 必错，而填错的后果是索引建在错误的 cast 上，查询静默变慢。

### 5.4 切换默认向量模型

```text
设为默认
  → 校验该 dim 是否有对应 HNSW 索引
      无 → 阻止，提示"该维度未建索引，需先执行迁移"
      有 → 确认："将重建 N 个分片的向量"
  → 写默认标记
  → 按新 model_id 批量入队
  → 页面显示进度
```

旧模型向量不删，保留 A/B 对比。

---

## 6. 开关矩阵

| 开关                        | 取值          | 作用                  |
| --------------------------- | ------------- | --------------------- |
| `SEARCH_LEXICAL_ENABLED`    | on/off        | 词面通道              |
| `SEARCH_SEMANTIC_ENABLED`   | on/off        | 语义通道              |
| `SEARCH_STRUCTURED_ENABLED` | on/off        | 条款号 / 文号精确通道 |
| `FUSION_MODE`               | off/rrf       | 多通道融合            |
| `RERANK_ENABLED`            | on/off        | 精排                  |
| `GATE_MODE`                 | off/shadow/on | 门禁                  |

降级链：

```text
语义通道失败（TEI 停/超时/扩展缺失） → 空候选 + warn
rerank 失败                          → 用融合分排序，跳过精排
门禁 shadow                          → 只记录，不拦截
全部通道失败                         → no-hit（不是 500）
```

---

## 7. 实验顺序

| 运行   | 配置              | 回答什么                                                     |
| ------ | ----------------- | ------------------------------------------------------------ |
| E0     | legacy            | 基线：`recall_any 0.587` / `recall_all 0.543` / `top1 0.261` |
| E0.5   | oracle 审计       | 60 题里有多少是数据 / golden 问题（纯 SQL，不跑模型）        |
| E1     | L0 字段修复       | `heading == content` 与 `title` 回填的独立贡献               |
| E2     | 词面通道          | 词面边际贡献                                                 |
| **E3** | **语义通道**      | **embedding 是否有助于知识库 ← 核心决策**                    |
| E4     | 词面 + 语义 + RRF | 融合是否优于单通道                                           |
| E5     | + rerank          | 精排贡献                                                     |
| E6     | + gate            | 拒答指标                                                     |

E0.5 与分片数无关：逐题核对期望条款**是否存在、是否唯一、标注是否正确**，输出 `answerable / ambiguous / missing / golden_wrong` 四类。

---

## 8. 验收

### 8.1 基础设施

```text
1. SELECT extversion FROM pg_extension WHERE extname='vector' 有值且 >= 0.8
2. 每条语义查询 EXPLAIN 出现 Index Scan using idx_pce_hnsw_1024
3. 换镜像后 60 题 parity 与 A 阶段结果一致
4. pg_dump → 新库 restore 成功（扩展随库一起装）
```

### 8.2 数据完整性

```text
5. 所有 enabled chunk 的 search_text 非空
6. 每个 chunk 在默认模型下有 >=1 条 embedding
7. part_no 连续 1..N，无空洞
8. 无孤儿 embedding
9. content_hash 与当前 embed_text 一致（无过期向量）
```

### 8.3 行为

```text
10. 停掉 embed 容器 → 问答可用（纯词面），不返回 500
11. 设默认模型 → 任务入队、进度可见、完成率 100%
12. 长分片（5989 字）→ part 数 = ceil(len / target_chars)，每段 <= max_tokens × 0.75
13. rerank 分数区间已确认，门禁阈值可定
14. 设 embedding 默认后，LLM 默认配置未被清空（§5.2 回归）
```

---

## 9. 风险

| 风险                      | 影响                    | 对策                                                                   |
| ------------------------- | ----------------------- | ---------------------------------------------------------------------- |
| 部分索引不命中            | 查询静默变慢（全表扫）  | 每条语义 SQL 上线前 `EXPLAIN`；cast 与 `WHERE dim=` 必须与索引定义一致 |
| 过滤导致 ANN 召回不足     | 返回条数不足且不报错    | pgvector ≥ 0.8 的 `iterative_scan` + `k_parts` 过采样                  |
| 镜像切换被误认为可回滚    | 回滚失败                | §1.5：回滚靠 `SEARCH_SEMANTIC_ENABLED=false`                           |
| 512 token 截断            | 长段尾部对向量不可见    | 切分目标 384 字；`part_no` 支持多段                                    |
| 换模型维度不同            | 无对应索引              | 部分索引按维度建；切换前校验                                           |
| `setDefault` 未加类型条件 | 清掉 LLM 默认配置       | §5.2 第一条 + 回归测试                                                 |
| CPU 争抢                  | 应用变慢                | sidecar `--cpus` + `OMP_NUM_THREADS`                                   |
| 词典变更                  | 存量 `search_text` 过期 | 全量重建入口 + 重建后校验非空                                          |
| TEI `/rerank` 版本差异    | 接口不可用              | 固定镜像版本，启动探活                                                 |

---

## 10. 已确认

1. **`clause` 回退路径要不要一起做 FTS？**
  不做 FTS，只用 `pg_trgm` 给现有 `LIKE` 兜底。`pg_trgm` 在 contrib 里、不用换镜像；`clause` 路径只有 1 篇政策（id=8，5 条）会走，`pcm_p0` 为 0。

2. **E3 的通过阈值。**
   `recall_any` 相对 E2 涨 ≥ 0.05 且 `top1` 不降 → 引入。可改。

3. **pgvector tag 固定到哪个具体版本。**
    0.8.x（需要 `iterative_scan`）。
