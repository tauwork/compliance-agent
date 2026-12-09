# Phase 2 · 样本门禁

> 日期：2026-12-09
> 样本：`docs/phase2/gold/annotations-role.jsonl`，18 个手写节点
> 判定：`LeaseSemanticAnalyzerTest.handGoldMeetsPhase2SampleGate` 断言五项都是 1.0，测试通过

| 指标 | 目标 | 样本结果 |
|---|---:|---:|
| 角色准确率 | ≥ 0.90 | 18/18 = 1.00 |
| norm 覆盖（要求有 norm 且证据片段被盖住） | ≥ 0.90 | 10/10 = 1.00 |
| 证据支撑率（坐标落在节点内，substring 相等） | ≥ 0.95 | 1.00 |
| 规则 precision（FACT 的字段 / 算子 / 取值） | ≥ 0.90 | 6/6 = 1.00 |
| 规则 recall | ≥ 0.80 | 6/6 = 1.00 |

结构校验：`python docs/phase2/validate_phase2_gold.py` → `rows=18 errors=0`。

## 这些数字不能外报成独立准确率

金标和 `semantic-roles.yml` 是同一次实现里写的。100% 只说明分析器遵守了这套已写明的口径。它不是第三人盲标，也没有覆盖 16/17/20 的全部节点。18 仍是 holdout，没有进这批样本。

## 还没做的生产切换

- 没有改 `ClauseItemService.split()`
- 没有写生产 `clause_item`
- `ClauseProjectionPlanner` 只生成 `UPSERT` / `INACTIVATE`
- V49 还没有打到正在跑的库上。当前 `pcm-app` 里没有这批类

## 已知缺口

- 没有白名单字段的禁止 / 义务只进 gap，不产 FACT。所以 recall 高，是因为金标里的 FACT 都是已经映射过的那 6 条
- `DIRECT_AGREEMENT_LAWFUL`、`SINGLE_SOURCE_LAWFUL` 只有候选代号，没有写入 `rule_predicate`
- `rule_version` 空表。执行仍读 `rule.dsl`，不回填历史规则
- 同一段里又有许可又有禁止时，节点角色取禁止，许可另记 norm
