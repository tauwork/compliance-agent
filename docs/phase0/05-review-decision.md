# Phase 0 · 评审结论与 Phase 1 Go/No-Go

> 状态：Phase 0 交付物 6/6  
> 日期：2026-12-08  
> 依据：`00-stop-loss.md`、`01-identity-mapping.md`、`02-gold-set/`、`03-baseline-report.md`、`04-schema-review.md`

---

## 1. 结论

**Go：进入 Phase 1（解析器 v1 shadow），但附条件。**

条件：

1. 结构金标 v0.1 需对关键条款做人工抽检后再冻结；
2. Phase 1 只写 shadow/staging，不写生产 `clause_item`；
3. 不替换生产 `ClauseItemService.split()`；替换在 Phase 2；
4. 不建表、不跑 Flyway、不写业务库；
5. 18 作为 holdout，19 作为 reference，均不进 Phase 1 门禁；
6. “政策 16 不得套到集体企业”继续留在 `applicability-holdout`，不进结构金标。

---

## 2. Baseline 摘要

数据源：`pcm PostgreSQL`；范围：政策 16 / 17 / 20；金标 v0.1。

| 指标 | 值 |
|---|---:|
| 金标节点数 | 274 |
| 当前 item 数 | 304 |
| 空 item | 0 |
| 碎片 item | 7（2.3%） |
| 无法映射 item | 0（0.0%） |
| 精确边界 P / R / F1 | 73.0% / 81.0% / **76.8%** |
| 重叠边界 P / R / F1 | 89.9% / 89.9% / **89.9%** |
| 编号错位率 | 5.3% |
| 引用解析 | N/A（当前解析器无 `document_edge`） |

分政策：

| 政策 | 金标节点 | 当前 item | 碎片 | 精确 F1 | 重叠 F1 | 编号错位率 |
|---|---:|---:|---:|---:|---:|---:|
| 16 | 125 | 137 | 0 | 78.6% | 91.8% | 0.0% |
| 17 | 72 | 82 | 5 | 72.7% | 86.4% | 18.2% |
| 20 | 77 | 85 | 2 | 77.8% | 89.6% | 2.9% |

---

## 3. 关键观察

1. **精确边界 F1 只有 76.8%，重叠 F1 89.9%**
   - 说明大量 item 覆盖了大体正确的内容，但边界不精确；
   - 这正是 Phase 1 要解决的问题。

2. **政策 17 最差**
   - 碎片 5 个，集中在第十四条；
   - 编号错位率 18.2%，部分来自第七条原文缺少“（一）”；
   - 说明“引用被当新项”和“原文编号缺失”都会导致错位。

3. **政策 20 第十五条仍有 2 个碎片**
   - `（三）项的情形处理；`
   - `（五）项的情形处理；`
   - 与评审中的例子一致。

4. **当前解析器没有 `document_edge`**
   - 引用解析基线为 N/A；
   - Phase 1 必须把引用/但书边作为可测输出。

5. **金标是机器辅助草稿**
   - 已覆盖 16/17/20 全部 clause；
   - 关键条款仍需人工抽检；
   - 不能把 v0.1 当作最终发布金标。

6. **检索不在本阶段评分，但数据完整性有观察项**
   - 当前 `policy_chunk`：130 条，117 enabled，19 条无 `clause_id`；
   - 当前 `policy_chunk_embedding`：0 条；
   - 当前 `policy_qa`：0 条；
   - 说明语义检索/QA 召回当前不具备可评条件，需确认环境快照或索引任务；
   - chunk/retrieval 改造在 Phase 2 随 `document_node` 投影推进。

---

## 4. Phase 1 范围

- 解析器 v1 只在 shadow/staging 运行；
- 输入：`StructureScanner` 的 `clause` + `clause.content`；
- 输出：`document_node` + `document_edge`（shadow）；
- 不写生产 `clause_item`；
- 不与旧解析器双写；
- 用 feature flag 控制；
- 对比同一套 16/17/20 金标。

Phase 1 Gate：

- boundary F1 ≥ 0.95；
- 碎片 0；
- 空 item 0；
- 编号连续性 100%；
- 引用解析率 ≥ 0.95。

---

## 5. 待拍板事项

1. 结构金标 v0.1 的关键条款人工抽检范围；
2. 政策 17 第七条原文缺少“（一）”的处理：按原文标注，还是补编号；
3. `document_node.role` 是否 Phase 0 schema 保留可空列；
4. `policy_family` 的 `UNIQUE(name, domain)` 是否启用；
5. 62 条 published 规则的回退/回填策略（Phase 0 先回退、不回填）；
6. 检索层（chunk/embedding/QA）是否单独立项，还是并入 Phase 2。

---

## 6. Phase 0 完成情况

- [x] 止损说明；
- [x] 身份对照表；
- [x] 结构金标 v0.1（16/17/20；18 holdout；19 reference）；
- [x] 金标不变式校验：340 行，0 错误；
- [x] Baseline 报告；
- [x] Schema 评审稿；
- [x] 评审结论；
- [x] 0 生产代码、0 Flyway、0 业务库写入；
- [x] 允许的一次性评测脚本已提供。

---

## 7. 一句话

> **Phase 0 完成：结构基线可复现，精确边界 F1 76.8%、重叠 F1 89.9%、碎片 7 个；结论是进入 Phase 1 shadow，但先人工抽检金标，不切生产。**

---

## 8. Phase 1 回填（2026-12-09）

- 金标升级为 v0.2：修正数字子项 `1. 2. 3.` 在第一个子项之后被误标为 ITEM 的类型错误；坐标与文本不变；
- 12 个关键条款已完成独立手工核对，见 `docs/phase1/06-gold-spotcheck.md`；
- 政策 17 第七条仍按原文保留：首项缺“（一）”，不自动补号；该条作为已知限制记录；
- Phase 1 新增 shadow 表（V48），仍不写 `clause_item`、不替换生产 `ClauseItemService.split()`；
- profile 已外置到 `parser-profiles.yml`，18/19 验证见 `docs/phase1/09-profile-holdout.md`。
