# Phase 1 · 解析器 v1 shadow

> 状态：Phase 1 A/B/C 已执行（2026-12-08）
> 目标：在 shadow 中运行确定性条内解析器，与 Phase 0 结构金标对比；不写生产 `clause_item`，不替换生产 `ClauseItemService.split()`。
> 替换生产解析发生在 Phase 2。

---

## 1. 这一阶段解决什么

不是只修“本条中的第二条”这一类引用，而是把“条 → 款 → 项 → 目”的结构边界切稳：

| 失败模式 | 旧实现 | Phase 1 |
|---|---|---|
| 正文引用被当成新项 | 切出 `项、第` 碎片 | 引用只记边，不切树 |
| 最后一项吞掉后续段落 | 备案义务挂到上一项 | 按句末标点拆独立段 |
| 编号按匹配序号重排 | 真（二）变（四） | 保留原文编号 |
| 原文缺号被自动补号 | 原文（二）变（一） | 不补号 |
| 换行续行 vs 新段落 | 误切/误并 | 上一行是否句末标点 |
| 款/项/目父子关系 | 平铺 | ITEM / SUBITEM 父子 |

Phase 1 只做结构，不做 role / norm / 规则。

---

## 2. A/B/C 三项交付

### A. document 落 shadow 表

- 表：`document_parse_run`、`document_node_shadow`、`document_edge_shadow`（V48）；
- 只存 shadow 结果，不替代 `clause_item`；
- 接口：
  - `POST /api/policies/{id}/structure/shadow/persist?profile=...`
  - `GET /api/policies/{id}/structure/shadow/nodes`
- 已在重建后的 `pcm-app` 上真实调用：16/17/20 分别落 125/72/77 节点，坐标不变式 0 错配，`clause_item` 未变；
- 详细说明：`08-shadow-persist.md`。

### B. parser profile 外置

- 编号体例、引用模式、但书模式、句末标点全部在 `parser-profiles.yml`；
- 内置 5 个 profile：`lease-default`、`lease-numeric-paren`、`lease-circled`、`lease-article-item`、`lease-combined`；
- 新增体例只改 YAML，不改 Java；
- 详细说明：`07-profile-externalization.md`。

### C. 金标抽检 + 独立核对

- 修正金标 v0.1 的 16 第十一/十二/十五条第 2/4/6 个数字子项被误标为 ITEM 的问题；
- 12 个关键条款用“阅读原文后的手工清单”独立核对；
- 详细说明：`06-gold-spotcheck.md`。

---

## 3. 代码

- `LeaseStructureParser`：条内结构解析（PARAGRAPH / ITEM / SUBITEM），引用/但书只作边；
- `ParserProfile` / `ParserProfileRegistry`：profile 外置与加载；
- `ShadowParseService`：只读 clause，返回 `document_node` / `document_edge`；
- `ShadowPersistService`：写 shadow 表；
- `StructureShadowController`：shadow 查询/落库接口；
- `LeaseStructureParserTest`：关键条款单测；
- `ParserProfileTest`：profile 切换单测；
- `ShadowPersistServiceTest`：shadow 落库路径单测（不碰 `clause_item`）；
- `ShadowExportTest`：一次性导出 shadow JSONL。

---

## 4. 约束

- 不写 `clause_item`；
- 不替换 `ClauseItemService.split()`；
- 不与旧解析器双写；
- 不接 `rebuild()`；
- 只新增 shadow 表，不改生产表结构；
- 18 holdout、19 reference 不进 Phase 1 门禁。

---

## 5. 复现

```bash
python docs/phase1/01-export_clauses.py

docker run --rm -v "${PWD}:/build" -w /build maven:3.9-eclipse-temurin-21 \
  mvn -q -pl policy-module -am \
  "-Dtest=ShadowExportTest" "-Dsurefire.failIfNoSpecifiedTests=false" \
  "-Dphase1.shadow.export=true" test

python docs/phase1/02-eval_shadow.py
python docs/phase1/06-gold-spotcheck.py
```

输出：

- `shadow/input.tsv`
- `shadow/annotations-{16,17,18,19,20}-shadow.jsonl`
- `shadow/shadow-manifest.json`
- `03-shadow.json` / `03-shadow-report.md`
- `06-gold-spotcheck.json` / `06-gold-spotcheck.md`

---

## 6. 当前结果

- 金标节点 274，Shadow 节点 274；
- 碎片 0，空节点 0，编号错位 0；
- 精确边界 F1 100%；
- 结构身份 F1（范围+类型+编号+父级+node_key）见 `03-shadow-report.md`；
- 条内项引用解析率 100%；
- 跨条引用 0%（Phase 1 不解析跨条，Phase 3 再做）。

注意：金标 v0.2 已修正数字子项类型错误，但仍与解析器同源；精确边界 100% 只说明实现一致，独立准确率以 `06-gold-spotcheck.md` 的手工核对为准。

---

## 7. Phase 1 Gate

| 指标 | 目标 | 当前 | 结果 |
|---|---:|---:|---|
| boundary F1 | ≥ 95% | 100% | PASS |
| 结构身份 F1 | ≥ 95% | 100% | PASS |
| 碎片节点 | 0 | 0 | PASS |
| 空节点 | 0 | 0 | PASS |
| 编号连续性 | 100% | 100% | PASS |
| 条内项引用解析率 | ≥ 95% | 100% | PASS |
| 跨条引用解析率 | Phase 3 目标 | 0% | N/A |

本阶段只 shadow，不切换生产。下一步：用 18/19 验证 profile 泛化，再进入 Phase 2 语义层。
