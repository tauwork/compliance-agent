# Phase 2 / Phase 3 · 语义层与适用性

> 状态：2026-12-09 已部分进入生产，下面第 3、4、5 节按代码和 pcm 库改正。影子表仍在，但不能把本稿里「未启用」的句子当成现状。

## 1. 角色

存储角色沿用现有 7 个，另加 3 个**不进 `clause_item`** 的语义标签：

| 标签 | 含义 | 是否产 norm |
|---|---|---|
| `VIOLATION` | 禁止。口语里的 PROHIBITION。norm.modality = `PROHIBITION` | 是，引导句除外 |
| `OBLIGATION` | 应当 / 必须 / 应报 | 是 |
| `PERMISSION` | 可以 | 是，但只产谓词候选，不产命中规则 |
| `CONDITION` | 应当包括、应当具备 | 是，清单，不产 FACT |
| `PROCEDURE` | 只有程序词、没有义务情态 | 是，清单 |
| `DEFINITION` | 所称 / 是指 | 否 |
| `OPEN_LIST` | 其他情形、包括但不限于（且不是“应当包括”） | 否 |
| `SCOPE` | 适用于 / 不适用 | 否 |
| `NARRATIVE` | 短标题 | 否 |
| `UNRESOLVED` | 没有信号 | 否。**不再默认成义务** |

`PROVISO` 仍是边，不是角色。但书不改主句角色。主句里的“不得”才把节点判成 `VIOLATION`。

同一节点多句冲突时，节点角色按 `VIOLATION > OBLIGATION > CONDITION > PERMISSION > PROCEDURE`。其余句子各自保留 norm。

“应报财政部门备案”是 `OBLIGATION`，不是 `PROCEDURE`。程序词只有在没有义务情态时才成立。

无自身情态的子项继承父项的 `PERMISSION / VIOLATION / OBLIGATION / CONDITION / PROCEDURE / OPEN_LIST`。

信号在 `policy-module/src/main/resources/semantic-roles.yml`。字段名 camelCase。

## 2. norm

内存对象 `NormRecord`，落库表 `document_norm_shadow`（V49）。

- 业务键：`norm_key = node_key + "#" + seq`
- 关联：`run_id + node_key` → `document_node_shadow`，另有 `policy_id / clause_id`
- 证据：`evidence_char_start/end` 是 clause 内容半开区间，且必须落在节点区间内
- 一个节点可以有多条 norm。但书单独一条，证据不含主句
- `DEFINITION / SCOPE / OPEN_LIST / NARRATIVE / UNRESOLVED` 和以“以下 / 下列 / 包括”收在冒号上的引导句，不产 norm

不写 `obligation`，不写 `control_point`。

## 3. 规则候选

只从 norm 来，见 `rulePatterns` / `predicateBindings`。

- `FACT`：禁止或义务，且字段在 `allowedFields`（对应已有 `rule_field`）。不在白名单的字段直接丢弃
- `PREDICATE`：许可项。`非公开 → NONPUBLIC_LAWFUL`，`协议租赁 → DIRECT_AGREEMENT_LAWFUL`，`单一来源 → SINGLE_SOURCE_LAWFUL`
- `CHECKLIST`：要件 / 程序
- 许可项不产 FACT
- 谓词已经写入 `rule_predicate`，不是「本阶段不插分支」。`NONPUBLIC_LAWFUL` 的 `policy_id` 为空，分支是政策 16 的 R1–R6。`DIRECT_AGREEMENT_LAWFUL` 挂政策 16 第十一条，只有唯一报名者。`SINGLE_SOURCE_LAWFUL` 挂政策 17 第十四条，只有 `bidder_count=1`。按 code 去重，政策 20 的合法情形写不进同一个 code。

## 4. clause_item 写入

`ClauseItemService.rebuild()` 在 `LeaseDocumentCutter.covers(policyId)` 为真时调用 `cutter.cut()`。政策 16–20 走这条路径，配置在 `document-cut.yml`。其余政策仍走 `split()`。

切分是 upsert，缺失项标 inactive，不 DELETE。政策 17、18 在重切之后，已发布规则的 `item_id` 仍指向 inactive 项。`LeaseRuleRelease` 只有显式调用才改挂；同一条里对不上唯一新项时不猜。

## 5. Phase 3

- 适用性：`applicability-policies.yml`。集体企业（南山区）命中 17 和 20，不命中 16
- 冲突：同一动作上许可对禁止。同级 → `UNDETERMINED`，两边都留。高效力只决定哪边适用，低效力 norm 仍记在冲突结果里
- `rule_version`：表已建。政策 16 的 62 条已发布规则有 v1。政策 17、18、20 的 9 条已发布规则没有版本，执行回退 `rule.dsl`。`DecomposeService.approve`、`RuleService.transition(publish)`、`RuleReviewService.publish` 只改 `rule.status`，不写版本，也不做发布前校验。`resolveUpdate` 的「替换为新标准」只改 `rule.dsl`；该规则已有 active 版本时，`RuleVersionSelector` 仍读旧版本。
- 意见单增加 `policy_ids / rule_version_ids / rule_set_version`。没有 active 版本时 `rule_set_version = rule-dsl-fallback`

## 6. 评测口径

样本：`docs/phase2/gold/annotations-role.jsonl`（18 个节点，手写理由）。

- 角色准确率 = 角色一致的节点 / 全部金标节点
- norm 覆盖 = `norm_expected=true` 且证据片段被某条 norm 覆盖的节点 / 这类节点
- 证据支撑率 = 证据坐标落在节点内且 substring 相等的 norm / 全部预测 norm
- 规则 precision = 预测 FACT 里字段、算子、取值都对上金标的比例
- 规则 recall = 金标 FACT 被预测到的比例

这批金标和信号表是同一次实现里写的，数字只说明实现遵守了这套口径，**不是独立盲标准确率**。18 仍不进这批评测。

## 7. 接口

- `GET /api/policies/{id}/structure/semantic`
- `POST /api/policies/{id}/structure/semantic/persist`

后者先写结构 shadow，再写角色 / norm shadow。
