# Phase 0 · 止损说明

> 状态：Phase 0 交付物 1/6  
> 目的：在改代码之前，明确哪些现有行为不能当稳定契约，避免后续在新结构上继续叠旧债。  
> 约束：本文档不要求改代码；它是后续设计和实现的禁止项。

---

## 1. 不能当稳定契约的两件事

### 1.1 `clause_item` 的 DELETE 再重建

现状：

- `ClauseItemService.rebuild(policyId)` 先 `DELETE` 该政策全部 `clause_item`，再重新插入；
- `rule.item_id` 没有外键约束，重建后可能指向已删除的 item；
- `clause_rule_status` 对 `item_id` 有级联删除；
- 外部系统不能依赖 item id 跨 rebuild 稳定。

结论：

> **`clause_item.id` 不是稳定业务身份。**  
> Phase 1/2 不允许把 `clause_item.id` 当作跨解析版本稳定的引用；需要稳定身份时使用 `clause_key` / `node_key`。

后续禁止：

- 不允许外部表直接依赖 `clause_item.id` 作为长期身份；
- 不允许两套解析器同时写 `clause_item`；
- 不允许在 rebuild 后静默丢失人工处置而不留记录。

### 1.2 `rule.code` 唯一 + 原地 `rule.version`

现状：

- `rule.code` 有唯一约束；
- `rule.version` 在 `touch()` 时原地加 1；
- 同一 `code` 留不下旧 DSL；
- 历史审核无法按 `asOfDate` 复现当时规则。

结论：

> **`rule.version` 不是不可变历史。**  
> 历史必须放 `rule_version`；`rule` 只作为当前头/工作流。

后续禁止：

- 不允许用 `rule.version` 作为审计依据；
- 不允许发布时原地覆盖 `rule.dsl` 而不留版本；
- 不允许把 draft 当作可执行规则。

---

## 2. 补充禁止项

1. **不把 `clearDecomposeProducts` 删除未发布规则当成版本管理**
   - 它只删未发布规则；
   - 已发布规则保留但没有版本链；
   - 重拆可能产生重复草稿。

2. **不把 `RuleCoverageService.reset` 清空人工处置当成台账**
   - 重拆会删除 `clause_rule_status`；
   - 人工处置结论会丢失；
   - 后续需要版本化台账，而不是 DELETE。

3. **不允许两套解析器同时写 `clause_item`**
   - Phase 1 新解析器只写 shadow/staging；
   - Phase 2 feature flag 切换后，旧解析器停止写；
   - 生产写协议：按 `(policy_id, node_key)` upsert，消失节点标 `inactive`，禁止 `DELETE`。

4. **不把 `rule_set` 当生效规则集**
   - `rule_set` 只是分类；
   - effective rule set 是运行时结果。

5. **不把外部法条复制进 `document_edge`**
   - 外部法条留在 `legal_reference`；
   - `document_edge` 只放文内引用、但书、例外、定义。

---

## 3. Phase 0 允许的例外

Phase 0 允许：

- 一个一次性评测脚本；
- 读取金标和现有解析结果；
- 不接 `rebuild()`；
- 不写 `clause_item`；
- 不写业务库；
- 不是解析器 v1。

---

## 4. 验收

- [ ] 工程/架构评审确认本文档；
- [ ] 后续 Phase 1/2 设计明确引用本文档；
- [ ] 不把本文档的禁止项带入新 schema；
- [ ] Phase 0 不产生生产代码、Flyway、业务库写入。

---

## 5. 一句话

> **`clause_item.id` 和 `rule.version` 都不能当稳定身份；历史放 `rule_version`，稳定结构身份放 `clause_key` / `node_key`，两套解析器不能同时写库。**
