# Phase 0 · 结构解析与规则治理

> 状态：Phase 0 已执行（2026-12-08）  
> 目标：在改生产代码之前，建立可复现的结构 baseline、冻结身份、产出 schema 评审稿。  
> 约束：0 生产代码、0 Flyway、0 业务库写入；允许一次性评测脚本。

---

## 1. 交付物

| # | 文件 | 说明 |
|---|---|---|
| 1 | `00-stop-loss.md` | 止损说明：DELETE-rebuild、rule.version、双写等禁止项 |
| 2 | `01-identity-mapping.md` | 政策/规则/语义/外部法条/规则集/快照身份对照 |
| 3 | `02-gold-set/` | 结构金标 v0.2：16/17/20 gold；18 holdout；19 reference；v0.2 修正数字子项类型错误 |
| 4 | `03-baseline-report.md` / `03-baseline.json` | 现有 `StructureScanner + ClauseItemService` 的 baseline |
| 5 | `04-schema-review.md` | schema 评审稿：document_node / document_edge / policy_family / policy 增列 / rule_version |
| 6 | `05-review-decision.md` | Phase 1 Go/No-Go 与待拍板事项 |

---

## 2. 金标范围

| 政策 | 角色 | 文件 |
|---|---|---|
| 16 深圳市本级政府物业出租办法 | gold | `02-gold-set/annotations-16-gold.jsonl` |
| 17 南山区股份合作公司集体资产租赁细则 | gold | `02-gold-set/annotations-17-gold.jsonl` |
| 20 深圳市集体企业财产租赁操作指引 | gold | `02-gold-set/annotations-20-gold.jsonl` |
| 18 众冠公司物业租赁制度 | holdout | `02-gold-set/annotations-18-holdout.jsonl` |
| 19 股份合作公司资产评估指导意见 | reference | `02-gold-set/annotations-19-reference.jsonl` |

金标只标结构，不标 role / norm / rule。  
18/19 不进入 Phase 1 门禁。

---

## 3. 复现

前置：本机 `pcm-postgres` 容器可访问，库为 `pcm`。

```bash
python docs/phase0/02-gold-set/build_gold.py
python docs/phase0/02-gold-set/validate_gold.py
python docs/phase0/03-eval_phase0.py
```

输出：

- `02-gold-set/annotations-*.jsonl`
- `02-gold-set/manifest.json`
- `03-baseline.json`
- `03-baseline-report.md`
- `02-gold-set/validation-report.json`

当前校验结果：340 行标注，0 错误，不变式通过。

脚本只读 DB 和现有解析结果，不接 `rebuild()`，不写 `clause_item`，不写业务库。

---

## 4. Baseline 摘要

| 指标 | 值 |
|---|---:|
| 金标节点数 | 274 |
| 当前 item 数 | 304 |
| 空 item | 0 |
| 碎片 item | 7（2.3%） |
| 无法映射 item | 0（0.0%） |
| 精确边界 F1 | 76.8% |
| 重叠边界 F1 | 89.9% |
| 编号错位率 | 5.3% |
| 引用解析 | N/A（当前解析器无 document_edge） |

检索数据观察：

- `policy_chunk`：130 条，117 enabled，19 条无 `clause_id`；
- `policy_chunk_embedding`：0；
- `policy_qa`：0；
- 本阶段不修检索，只记录数据完整性；语义检索/QA 当前不具备可评条件。

---

## 5. 结论

**Go：进入 Phase 1 shadow，但先人工抽检关键条款金标。**

Phase 1 只写 shadow/staging，不替换生产 `ClauseItemService.split()`；替换在 Phase 2。  
Phase 1 Gate：boundary F1 ≥ 0.95、碎片 0、空 item 0、编号连续性 100%、引用解析率 ≥ 0.95。

---

## 6. 不在 Phase 0

- 解析器 v1；
- 角色/norm 金标；
- 规则生成；
- 建表 / Flyway；
- 生产代码；
- 检索层改造；
- “新文档不改 Java”。
