# 评审：政策检索库从 MySQL 迁 PostgreSQL 的合理性及「MySQL + 向量库」选型对比（gemini）

> 评审日期：2026-12-01 ｜ 评审模型：gemini  
> 评审对象：`agent-module` 检索层（`ChatRecallService`、`HybridRecallService`、三通道召回、`EvidenceGate`）、`policy-module` 索引链路（`ChunkIndexer`、`ChunkTokenizer`）、`docs/整体迁PG实施方案.md`、`docs/检索层-POC方案.md`、`V17`–`V20` 迁移与 `docker-compose.yml`  
> 结论：**从 MySQL 迁到 PostgreSQL + pgvector 在本项目场景下合理且已完成兑现；在当前与可预见规模下，「MySQL + 独立向量库」更复杂而非更合理，建议保持现有 PG + pgvector 方案不变。**

---

## 一、核心结论

1. **从 MySQL 迁到 PG，在当前项目里是合理的**——核心原因不是泛泛的「PG 比 MySQL 好」，而是它让**词面检索 + 语义检索 + 业务数据落在同一个库、同一条 SQL、同一个事务里**，直接解决了政策检索最关键的痛点：**带强业务过滤的向量召回**。
2. **「MySQL + 独立向量库（Milvus / Qdrant / Weaviate 等）」在当前规模下是「更复杂」而不是「更合理」**。它会把目前一条 SQL 解决的事拆成两套存储 + 双写与删除级联一致性 + 应用侧后过滤，而换来的高吞吐 ANN 能力在当前数据量下完全用不上。
3. **阶段视角**：A 阶段迁 PG 时向量需求尚未落地，当时的价值是「行为对齐 + 为 B 阶段铺路」；B 阶段上线后该投资已经兑现，现在回退到 MySQL 的收益为负。

---

## 二、现有检索库代码形态（事实盘点）

当前检索层已是「三通道召回 + RRF 融合 + TEI 重排 + 证据门禁」的混合架构（`HybridRecallService`），同时保留 `ChatRecallService` 作为 `legacy` 回退链路：

| 模块 / 通道 | 代码位置 | 底层机制 | 数据库依赖 |
|---|---|---|---|
| 词面通道 `LexicalRecallChannel` | `agent-module/.../retrieval/LexicalRecallChannel.java` | Java 侧 `ChunkTokenizer`（jieba `INDEX` 模式 + 停用词过滤）生成 `search_text` → PG 生成列 `search_vector`（`to_tsvector('simple', ...)`）→ GIN 索引 `@@` 匹配 + `ts_rank_cd` | PG `tsvector` + 生成列 + GIN |
| 语义通道 `SemanticRecallChannel` | `agent-module/.../retrieval/SemanticRecallChannel.java` | query 加指令前缀 → TEI `/embed` → `policy_chunk_embedding` 的 `<=>` 余弦距离 + 按维度部分 HNSW 索引，`hnsw.iterative_scan` + `k_parts` 过采样，再按 `chunk_id` 聚合取 `min(dist)` | PG `pgvector`（≥ 0.8）+ HNSW 部分表达式索引 |
| 结构通道 `StructuredRecallChannel` | `agent-module/.../retrieval/StructuredRecallChannel.java` | 条款号（`第X条` 中阿互转）/ 文号正则提取后精确匹配 `clause.clause_no` / `policy.doc_no` | 标准 SQL |
| 融合 / 特征 / 重排 / 门禁 | `RrfFusion` / `FeatureCalculator` / `HybridRecallService.rerank` / `EvidenceGate` | RRF 名次融合 → 词项覆盖率/短语/领域特征 → TEI `/rerank` → 门禁（`off / shadow / on`） | 应用层 + 外部 TEI 容器 |
| 写入与同步 | `policy-module/.../search/ChunkIndexer.java`、`EmbeddingJobService`、`EmbeddingWorker` | 分片落库同步写 `search_text`，异步任务表 `embedding_job` 批量调 TEI 写 `policy_chunk_embedding`；外键 `ON DELETE CASCADE` | PG 事务 + 外键级联 |

关键事实：语义通道中的业务过滤条件（`c.enabled`、`c.unit_type IN ('clause','table','preamble','paragraph')`、`c.policy_id IN (...)`、以及上游按用户角色解析的 `library_id` 与 `expire_date`）与向量 ANN 检索、按 `chunk_id` 聚合**在同一个 SQL 查询内完成**（`SemanticRecallChannel.java:91-113`）。

---

## 三、为什么从 MySQL 迁到 PG 是合理的

### 1. 过滤型向量召回，pgvector 同库同查询是最简闭环

政策问答的召回不是「全库找最相近的 TopK 向量」，而是「在**未过期、当前用户有库权限、分片已启用、单元类型可引用、指定模型与维度**的范围内，按 part 找近邻再归并到 chunk」。

- 在 PG + pgvector 中：一条 CTE SQL 完成 ANN + 关联 `policy_chunk` 过滤 + `GROUP BY chunk_id` 取最小距离；配合 pgvector 0.8 的 `hnsw.iterative_scan = relaxed_order` 与 `k_parts` 过采样，避免过滤后候选不足。
- 数据一致性上：`policy_chunk_embedding.chunk_id` 直接 `REFERENCES policy_chunk(id) ON DELETE CASCADE`，重建或删除分片时不会产生孤儿向量。

### 2. 词面通道同时受益于可控分词 + GIN

`LexicalRecallChannel` 采用「Java 侧 jieba 分词写 `search_text` + PG `simple` 配置转 `tsvector` + GIN 索引」：

- 分词规则、用户词典（`app.search.user-dict`）、停用词完全由 Java 控制，词典变更可通过 `/api/search/text/backfill` 重建；
- MySQL 8 虽然内置 `FULLTEXT + ngram`，但 ngram 是固定字长切分，无法挂领域词典，也拿不到等价的 `ts_rank_cd` 诊断分。

也就是说，**词面和语义两个核心通道都直接建立在 PG 的能力之上**，并非只为了向量才迁库。

### 3. 迁移风险已通过 Parity Gate 实证消化

根据 `docs/整体迁PG实施方案.md` 第 15 节实施记录：

- 28 张业务表迁入 PG 后，60 题评测集逐题 `sources` 集合与顺序 **0 差异**；
- 8 项核心聚合指标（`recall_any=0.587`、`recall_all=0.543`、`top1_accuracy=0.261` 等）与 MySQL 基线**完全相等**；
- 审计日志哈希链校验 `valid=true`。

最大的迁移风险（方言差异导致召回或业务行为漂移）已经用评测集验证完毕，属于沉没且已兑现的成本。

---

## 四、「MySQL + 独立向量库」对比分析：为什么在当前场景不更合理

如果改为「MySQL 存业务与分片 + 独立向量库（Milvus / Qdrant 等）存向量」，架构变化如下：

| 对比维度 | 现状：PG + pgvector | 替代方案：MySQL + 独立向量库 |
|---|---|---|
| **存储与事务边界** | 单库单事务；`chunk` 与 `embedding` 同库，外键级联清理 | 跨系统双写；分片新增/编辑/禁用/删除、政策重建都必须同步操作向量库，需额外处理补偿与孤儿清理 |
| **权限与状态过滤** | 直接 `JOIN policy_chunk` 在同一条 SQL 内过滤 `enabled / unit_type / policy_id` | 方案 A：把 `policy_id / enabled / unit_type` 等标量冗余进向量库做 payload 过滤，所有状态变更都要同步刷新向量库 metadata；方案 B：向量库裸查 TopN 再回 MySQL 过滤，容易在权限窄或禁用多时出现**返回条数不足且不报错** |
| **part → chunk 聚合** | SQL 内 `GROUP BY chunk_id` 取 `min(dist)` 后再 `LIMIT k_sem` | 向量库普遍以单条 vector（即 part）为返回粒度，需多取候选回应用层按 `chunk_id` 去重归并 |
| **词面检索** | 同库 `tsvector` + GIN | 仍需在 MySQL 用 `FULLTEXT ngram` 或再引一套 ES/Meilisearch，进一步放大组件数量 |
| **运维与部署复杂度** | 单一 `pgvector/pgvector:0.8.0-pg16` 容器（外加可选 TEI） | MySQL + 向量库（Milvus 含 etcd/MinIO 等组件，即便 Qdrant 单容器也多一套持久化、备份、监控与探活） |
| **性能收益是否用得上** | 当前 `pcm` 仅 353 个 enabled chunk（`pcm_p0` 35 个）；即便增长到 10 万～100 万 chunk，1024 维向量 + HNSW 索引也在数百 MB 到数 GB 级，PG 单机完全可承载 | 独立向量库的分布式 ANN、分片与吞吐优势通常在**千万级以上向量**或高并发检索下才体现，当前规模下属于能力过剩 |

一句话总结：**用「MySQL + 向量库」是用确定的双写与过滤复杂度，去换一个在百万级分片以内都用不上的检索吞吐上限。**

---

## 五、什么条件下才应该考虑「MySQL + 独立向量库」

只有在以下前提成立时，「MySQL + 向量库」才会比当前方案更合理：

1. **向量规模突破单机 PG 舒适区**：分片/段落向量达到千万～亿级，HNSW 索引构建内存（`maintenance_work_mem`）与 VACUUM 成为瓶颈，需要独立分片、GPU 索引或冷热分层。
2. **基础设施强约束**：生产环境只提供托管 MySQL，且托管 PG 不允许开启 `vector` 扩展（或版本低于 0.8 无法支持过滤场景下的 `iterative_scan`），同时公司已有现成的公共向量库服务可直接接入。
3. **团队运维能力单边集中**：DBA 团队只维护 MySQL + 既定向量库，完全不接手 PG。

在本项目（单机 Docker Compose 交付、政策分片规模百级到万级、强调权限/有效期/启用状态强过滤与可审计）中，上述三条均不成立。

---

## 六、保留现有方案的注意事项（持续关注项）

维持 PG + pgvector 方案的前提下，日常演进只需守住以下已识别的边界（均已在代码与方案中落位）：

1. **部分索引命中校验**：语义查询 SQL 中的 `WHERE e.dim = N` 与 `e.embedding::vector(N) <=> CAST(? AS vector)` 必须与 `V19` 中的部分 HNSW 索引定义严格一致；新增模型维度时需先建对应维度的部分索引并 `EXPLAIN` 验证。
2. **写入入口收敛**：所有 `policy_chunk` 的新增与正文修改必须经过 `ChunkIndexer`，确保 `search_text` 不为空且触发 `embedding_job` 入队。
3. **回滚手段靠开关而非换镜像**：线上如需回退检索行为，使用 `SEARCH_MODE=legacy`（或细分通道开关），不要把 `pgvector` 镜像直接切回不含扩展的 `postgres:16`。
