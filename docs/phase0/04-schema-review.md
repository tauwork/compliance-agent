# Phase 0 · Schema 评审稿

> 状态：Phase 0 交付物 5/6  
> 性质：评审稿，不是 Flyway，不执行。  
> 范围：`document_node`、`document_edge`、`policy_family`、`policy` 增列、`rule_version`。  
> 不在本阶段：`norm`、冲突表、`audit_snapshot`、`clause_item.node_id` 生产迁移、`rule` 适用性字段。

---

## 1. 评审结论摘要

- 政策身份：`policy` 行 = 版本，新增 `policy_family`，不建 `policy_version`、不迁外键；
- 规则身份：`rule.code` 稳定，历史放 `rule_version`；
- 结构身份：`document_node` 挂在已有 `clause` 上，不产出章/节/条节点；
- 稳定键：`node_key = clause_key + 局部路径`，重复条号不撞键；
- 坐标系：归一化后 `clause.content` 半开区间，不变式 `substring == text`；
- 引用/但书：只作 `document_edge`，不作节点；
- 外部法条：继续用 `legal_reference`。

---

## 2. `policy_family`

| 字段 | 类型 | 说明 |
|---|---|---|
| id | BIGSERIAL | 主键 |
| name | VARCHAR(255) | 政策族名称 |
| domain | VARCHAR(16) | lease / asset / guarantee |
| jurisdiction | VARCHAR(64) | 国家/省/市/区/企业 |
| authority_level | VARCHAR(32) | 法律/行政法规/地方性法规/规章/规范性文件/内部制度 |
| description | TEXT | 说明 |
| created_at | TIMESTAMPTZ | 创建时间 |

索引/约束：

- PK(id)；
- INDEX(domain, jurisdiction)；
- UNIQUE(name, domain) 可选，需确认同名政策族是否允许。

---

## 3. `policy` 增列

| 字段 | 类型 | 说明 |
|---|---|---|
| family_id | BIGINT NULL | 关联 policy_family |
| supersedes_id | BIGINT NULL | 替代的 policy 行 |
| amends_id | BIGINT NULL | 修改的 policy 行 |
| parser_version | VARCHAR(32) | 解析器版本 |
| effect_status | VARCHAR(16) | pending / effective / superseded / repealed；默认 pending |
| version_label | VARCHAR(32) | 可选展示 |

保留：

- `policy.status`：拆解状态 draft / decomposing / decomposed；
- `policy.effect_date` / `policy.expire_date`：政策生效/失效日期。

约束：

- `effect_status=effective` 且 `expire_date` 已过，执行时视为无效；
- 同一 family、同一 asOfDate 最多一个 effective，除非另有适用范围；
- 不新增 `policy.effective_from/effective_to`。

索引：

- INDEX(family_id)；
- INDEX(effect_status, effect_date)；
- INDEX(supersedes_id) / INDEX(amends_id)。

---

## 4. `document_node`

| 字段 | 类型 | 说明 |
|---|---|---|
| id | BIGSERIAL | 主键 |
| policy_id | BIGINT | 关联 policy |
| clause_id | BIGINT | 所有节点归属的 clause；根就是该条 |
| clause_key | VARCHAR(160) | 继承 `Clause.clauseKey`（policyId + 归一化条号 + occurrence） |
| parent_id | BIGINT NULL | 父节点；根节点为空 |
| node_key | VARCHAR(200) | 稳定键 = `clause_key/局部路径` |
| node_type | VARCHAR(16) | PARAGRAPH / ITEM / SUBITEM / SENTENCE / TABLE / NOTE |
| level | INT | 层级 |
| marker | VARCHAR(32) | 原文标记 |
| marker_seq | INT | 原文编号数值 |
| seq | INT | 同级顺序 |
| char_start | INT | 相对归一化 clause.content |
| char_end | INT | 相对归一化 clause.content |
| source_char_start | INT NULL | 由摄取层换算，可空 |
| source_char_end | INT NULL | 由摄取层换算，可空 |
| page_no | INT NULL | 页码 |
| line_no | INT NULL | 行号 |
| bbox | JSONB NULL | 可空；DocBlock 现状未提供 bbox |
| text | TEXT | 必须等于 clause.content.substring(char_start, char_end) |
| text_hash | CHAR(64) | 文本哈希 |
| role | VARCHAR(16) NULL | Phase 2 填充 |
| role_confidence | NUMERIC(5,2) NULL | Phase 2 |
| parser_version | VARCHAR(32) | 解析器版本 |
| status | VARCHAR(16) | active / inactive |
| created_at | TIMESTAMPTZ | 创建时间 |

约束/索引：

- PK(id)；
- UNIQUE(policy_id, node_key)；
- UNIQUE(clause_id, node_key)；
- INDEX(policy_id, node_type)；
- INDEX(clause_id)；
- INDEX(parent_id)。

关键评审点：

- 是否保留 `SENTENCE` 节点？建议保留，但不投影到 `clause_item`；
- `node_key` 是否用 `/` 分隔？只要稳定即可；
- `bbox` 现在没有来源，先可空，不阻塞 Phase 1；
- `role` 列是否 Phase 2 再加？建议保留可空列，Phase 0/1 不写。

---

## 5. `document_edge`

| 字段 | 类型 | 说明 |
|---|---|---|
| id | BIGSERIAL | 主键 |
| policy_id | BIGINT | 政策 |
| from_node_id | BIGINT | 引用/但书来源 |
| to_node_id | BIGINT NULL | 目标；可空 |
| edge_type | VARCHAR(16) | REFERENCE / PROVISO / EXCEPTION / DEFINITION |
| target_text | TEXT | 引用文本 |
| from_char_start | INT NULL | 相对父节点 text |
| from_char_end | INT NULL | 相对父节点 text |
| status | VARCHAR(16) | RESOLVED / UNRESOLVED |
| confidence | NUMERIC(5,2) | 置信度 |
| parser_version | VARCHAR(32) | 解析器版本 |
| created_at | TIMESTAMPTZ | 创建时间 |

约束/索引：

- INDEX(from_node_id)；
- INDEX(to_node_id)；
- INDEX(policy_id, edge_type)；
- INDEX(status)。

关键评审点：

- `REFERENCE`/`PROVISO` 只作边，不生成 `document_node`；
- 外部法条不进入本表；
- 同一段多处引用靠 `from_char_*` 区分。

---

## 6. `rule_version`

| 字段 | 类型 | 说明 |
|---|---|---|
| id | BIGSERIAL | 主键 |
| rule_id | BIGINT | 关联 rule |
| version_no | INT | 版本号 |
| dsl | TEXT | 不可变 DSL |
| severity | VARCHAR(8) | 等级 |
| effective_from | TIMESTAMPTZ | 生效 |
| effective_to | TIMESTAMPTZ NULL | 失效 |
| status | VARCHAR(16) | active / superseded / repealed |
| supersedes_id | BIGINT NULL | 上一个版本 |
| created_at | TIMESTAMPTZ | 创建时间 |
| created_by | VARCHAR(64) | 创建人 |

约束/索引：

- UNIQUE(rule_id, version_no)；
- INDEX(rule_id, effective_from, effective_to)；
- INDEX(status)。

不可变列：

- `dsl`、`severity`、`effective_from`、`version_no`；
- 只允许修改 `status`、`effective_to`。

执行：

- 有 active `rule_version` 时只读它；
- 无版本时回退读 `rule.dsl`（已知缺口，Phase 0 先接受）；
- `rule.dsl` 只作为 draft/trial 工作副本。

---

## 7. 不在本阶段

- `norm`；
- `norm_conflict` / `conflict_resolution`；
- `audit_snapshot` / `precheck_opinion` 增列；
- `clause_item.node_id`；
- `rule.policy_id / norm_id / priority / conflict_group_id`；
- 任何 Flyway。

---

## 8. 评审 Checklist

- [ ] `policy` 行=版本，不建 `policy_version`；
- [ ] `effect_status` 与 `policy.status` 不混用；
- [ ] `document_node` 不产出章/节/条节点；
- [ ] `node_key` 带 `clause_key`；
- [ ] `char_start/char_end` 坐标系唯一；
- [ ] `text == clause.content.substring(...)`；
- [ ] `REFERENCE/PROVISO` 只作边；
- [ ] `rule_version` 不可变列明确；
- [ ] 不执行 Flyway；
- [ ] 18/19 不进入 Phase 1 门禁。
