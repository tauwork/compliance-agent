# Phase 1 · A：document shadow 表

> 目标：让 document 树可见、可查、可对比，但仍不进入生产 `clause_item`。

---

## 1. 三张表

| 表 | 作用 |
|---|---|
| `document_parse_run` | 一次解析运行：政策、解析器版本、profile、节点/边/碎片计数 |
| `document_node_shadow` | 条内结构节点：PARAGRAPH / ITEM / SUBITEM |
| `document_edge_shadow` | 引用/但书/例外边，不生成节点 |

迁移：`app/src/main/resources/db/migration/V48__document_shadow.sql`

### 设计约束

- 所有表名带 `_shadow`（run 表除外），明确不是生产结构；
- 不修改 `clause` / `clause_item`；
- `run_id` 级联删除，可保留多次解析历史；
- `node_key` 在同一个 run 内唯一；
- 坐标系仍是归一化后的 `clause.content` 半开区间。

---

## 2. 接口

### 2.1 只解析，不落库

```http
GET /api/policies/{id}/structure/shadow?profile=lease-default
```

### 2.2 解析并落 shadow 表

```http
POST /api/policies/{id}/structure/shadow/persist?profile=lease-default
```

返回：

```json
{
  "runId": 1,
  "policyId": 16,
  "profileCode": "lease-default",
  "parserVersion": "lease-structure-2",
  "clauseCount": 38,
  "nodeCount": 125,
  "edgeCount": 10
}
```

### 2.3 读取最近一次 shadow 结果

```http
GET /api/policies/{id}/structure/shadow/nodes
```

返回 run + nodes + edges；没有运行记录时 404。

### 2.4 profile 列表

```http
GET /api/policies/structure/shadow/profiles
```

---

## 3. 开关

```yaml
app:
  structure:
    parser:
      shadow-enabled: true
```

关闭后以上接口全部 404。

---

## 4. 应用迁移

V48 已在开发库通过 Flyway CLI 执行（`flyway_schema_history` 版本 48），表已创建：

```text
document_parse_run
document_node_shadow
document_edge_shadow
```

生产/其他环境仍由应用启动时的 Flyway 自动执行。不要先手工建表再让 Flyway 跑，否则会因表已存在而失败。

迁移只新增 shadow 表，不改任何生产表。

---

## 5. 测试

`ShadowPersistServiceTest`（Mockito）验证落库路径：

- 一次 `persist()` 写 1 条 `document_parse_run`、N 条 `document_node_shadow`、M 条 `document_edge_shadow`；
- run id 回填后节点/边挂到同一 run；
- 不调用 `clause_item` 相关 Mapper。

运行（与解析器/profile 测试一起）：

```bash
docker run --rm -v "${PWD}:/build" -v pcm-m2-cache:/root/.m2 -w /build \
  maven:3.9-eclipse-temurin-21 \
  mvn -q -pl policy-module -am \
  "-Dtest=LeaseStructureParserTest,ParserProfileTest,ShadowPersistServiceTest" \
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

当前结果：11 个测试全绿（5 + 5 + 1）。

---

## 6. 真实接口验证（2026-12-09）

重建 `pcm-app` 后，用真实 HTTP 调用验证：

| 请求 | 结果 |
|---|---|
| `GET /api/policies/structure/shadow/profiles` | 返回 5 个 profile |
| `POST /api/policies/16/structure/shadow/persist?profile=lease-default` | runId=1，38 条，125 节点，10 边 |
| `POST /api/policies/17/structure/shadow/persist?profile=lease-default` | runId=2，25 条，72 节点，17 边 |
| `POST /api/policies/20/structure/shadow/persist?profile=lease-default` | runId=3，28 条，77 节点，17 边 |
| `GET /api/policies/16/structure/shadow/nodes` | run=1，125 节点，10 边 |

DB 校验：

- 三条 run 的 `actual_nodes` / `actual_edges` 与 run 表计数一致；
- 坐标不变式 `content[char_start:char_end] == text` 错配 0；
- `clause_item` 行数未变（357），落库只写三张 shadow 表。

profile 泛化（live）：

- 18 `lease-default`：42 节点，无 `（1）` 项；
- 18 `lease-numeric-paren`：43 节点，识别出 7 个数字括号项；
- 两次调用之间未改 Java，验证 B 项外置生效。

> 启动修复：新增 Mapper 包 `com.pcmvp.policy.structure.parser.persist` 需要加入
> `PolicyComplianceApplication` 的 `@MapperScan`，否则 `ShadowPersistService` 注入失败。

---

## 7. 不做什么

- 不写 `clause_item`；
- 不替换 `ClauseItemService.split()`；
- 不接 `rebuild()`；
- 不让检索/预审读取 shadow 表；
- 不把 shadow 表当最终 `document_node` 生产模型。

Phase 2 再决定是否把 shadow 表升级为正式 `document_node` / `document_edge`。
