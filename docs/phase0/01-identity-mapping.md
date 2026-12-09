# Phase 0 · 身份对照表

> 状态：Phase 0 交付物 2/6  
> 目的：把政策、规则、语义、外部法条、规则集、快照的身份关系一次写清，避免后续出现两套定义。

---

## 1. 政策身份

| 概念 | 身份 | 说明 |
|---|---|---|
| 政策族 | `policy_family.id` | 跨版本稳定；`name / domain / jurisdiction / authority_level` |
| 政策版本 | `policy.id` | **现有 `policy` 行就是一个版本**；不新建 `policy_version`，不迁外键 |
| 拆解状态 | `policy.status` | `draft / decomposing / decomposed` |
| 效力状态 | `policy.effect_status` | `pending / effective / superseded / repealed` |
| 生效/失效 | `policy.effect_date` / `policy.expire_date` | 政策日期只用这两个；不新增 `effective_from/effective_to` |
| 替代/修改 | `policy.supersedes_id` / `policy.amends_id` | `supersedes` 时旧行必须 `superseded` 并写 `expire_date`；`amends` 时旧行仍可 `effective` |

规则：

- 同一 family、同一 `asOfDate` 最多一个 `effective`，除非另有适用范围；
- `effect_status=effective` 但 `expire_date` 已过，执行时视为无效；
- 不使用 `expired` 状态，到期用 `expire_date` 判断。

---

## 2. 规则身份

| 概念 | 身份 | 说明 |
|---|---|---|
| 规则头 | `rule.id` / `rule.code` | `rule.code` 稳定唯一；不改成每版一行 rule |
| 工作流状态 | `rule.status` | `draft / trial / published / rejected` |
| 不可变历史 | `rule_version` | 发布时插入；`dsl / severity / effective_from / version_no` 不可变 |
| 生效历史状态 | `rule_version.status` | `active / superseded / repealed` |
| 执行版本 | `rule_version` | 有 active 版本时只读它，不读 `rule.dsl` |
| 工作副本 | `rule.dsl` | 只作为 draft/trial 工作副本；不是审计依据 |

已知缺口：

- 现有 62 条 published 规则没有 `rule_version`；
- Phase 0 采纳“先回退、不回填”；
- 在回填或下次发布之前，不宣称这 62 条可审计；
- 一旦存在 active `rule_version`，执行只读它。

---

## 3. 租赁语义链

```text
旧流水线 / 五级视图：
  clause → obligation → control_point

租赁规则：
  clause_item / document_node → norm → rule
```

规则：

- `norm` 是租赁规则的唯一输入；
- `obligation / control_point` 保留给旧流水线和五级视图；
- `norm` 不喂 `obligation`；
- `obligation` 不作为租赁规则输入；
- Phase 0 只写清关系，不建 `norm` 表。

---

## 4. 外部法条 vs 文内引用

| 类型 | 载体 | 内容 |
|---|---|---|
| 外部法条 | `legal_reference` | `raw_text / law_name / law_article / relation_type / status / external_law_id` |
| 文内引用 | `document_edge` | `REFERENCE`（本条/前款/第X条/第X款第（X）项） |
| 但书/例外 | `document_edge` | `PROVISO / EXCEPTION` |
| 定义 | `document_edge` | `DEFINITION` |

禁止：

> 不把外部法条复制进 `document_edge`；`document_edge` 只放文内结构关系。

---

## 5. 规则集 vs 生效规则集

| 概念 | 身份 | 说明 |
|---|---|---|
| 规则集 | `rule_set` | 分类整理；不参与判定 |
| 生效规则集 | 运行时结果 | 按 scenario + asOfDate + 适用范围算出的 effective rule set |

禁止：

> 不把运行时 effective rule set 写入 `rule_set`。

---

## 6. 审核快照

后续接入现有 `precheck_opinion.fact_snapshot`：

- 不另起一套意见单；
- 增加 `policy_ids`（不是 `policy_version_ids`，不存在 policy_version 表）；
- 增加 `rule_version_ids`、`rule_set_version`；
- 必要时增加子表 `precheck_opinion_rule_version`；
- 历史案件重开用快照，不用最新规则。

---

## 7. 一句话

> **政策行=版本；规则头稳定、历史进 rule_version；租赁规则只从 norm 来；外部法条留 legal_reference；rule_set 只是分类；快照接 precheck_opinion.fact_snapshot。**
