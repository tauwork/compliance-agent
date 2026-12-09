# Phase 1 · 实现说明

> 状态：Phase 1 shadow 实现  
> 目标：替换分项方式的“候选实现”，只 shadow，不切生产。

---

## 1. 新增代码

| 文件 | 作用 |
|---|---|
| `policy-module/.../structure/parser/ClauseText.java` | 解析器输入，只依赖 JDK |
| `policy-module/.../structure/parser/DocumentNode.java` | 结构节点（PARAGRAPH / ITEM / SUBITEM） |
| `policy-module/.../structure/parser/DocumentEdge.java` | 引用/但书/例外/定义边 |
| `policy-module/.../structure/parser/ParserDiagnostics.java` | 碎片/空节点/编号异常诊断 |
| `policy-module/.../structure/parser/ShadowParseResult.java` | shadow 结果 |
| `policy-module/.../structure/parser/LeaseStructureParser.java` | 确定性条内解析器（profile 驱动） |
| `policy-module/.../structure/parser/ParserProfile.java` | 编号体例/引用/但书配置 |
| `policy-module/.../structure/parser/ParserProfileRegistry.java` | 加载 `parser-profiles.yml` |
| `policy-module/.../structure/parser/ShadowParseService.java` | 只读 clause，返回 shadow 结果 |
| `policy-module/.../structure/parser/persist/*` | shadow 落库实体、Mapper、Service |
| `policy-module/.../structure/parser/StructureShadowController.java` | shadow 查询/落库接口 |
| `policy-module/src/main/resources/parser-profiles.yml` | 5 个内置 profile |
| `policy-module/src/test/.../LeaseStructureParserTest.java` | 关键条款单测 |
| `policy-module/src/test/.../ParserProfileTest.java` | profile 切换单测 |
| `policy-module/src/test/.../ShadowExportTest.java` | 一次性 shadow JSONL 导出 |
| `app/src/main/resources/db/migration/V48__document_shadow.sql` | shadow 表 |

---

## 2. 解析规则

- 输入：`clause.content`，不重新识别章/节/条；
- 编号体例由 `parser-profiles.yml` 决定，不写死在 Java：
  - `lease-default`：`（一）` → ITEM，`1.` / `1、` → SUBITEM；
  - `lease-numeric-paren`：`（1）` → ITEM；
  - `lease-circled`：`①` → SUBITEM；
  - `lease-article-item`：`第一项` → ITEM；
  - `lease-combined`：以上组合；
- 非标记行：上一行以 `。；;！？` 结束 → 新 PARAGRAPH，否则续行；
- 引用/但书只作 `document_edge`，不作节点；
- `（二）（三）项` 识别为两个引用边；
- 数字编号 `1.` 后禁止紧跟数字，避免 `1.5亿元` 误切；
- 保持原文编号，不按匹配序号重排。

---

## 3. 不变量

```text
clause.content.substring(char_start, char_end) == node.text
```

- 坐标系：归一化后 `clause.content` 半开区间；
- 不先 trim 再记偏移；
- 单测对关键条款逐节点断言。

---

## 4. API

```http
GET  /api/policies/{id}/structure/shadow?profile=lease-default
POST /api/policies/{id}/structure/shadow/persist?profile=lease-default
GET  /api/policies/{id}/structure/shadow/nodes
GET  /api/policies/structure/shadow/profiles
```

返回：

```json
{
  "policyId": 17,
  "nodes": [
    {
      "policy_id": 17,
      "clause_id": 354,
      "clause_key": "17:第14条:1",
      "node_key": "17:第14条:1/i2",
      "node_type": "ITEM",
      "marker": "（一）",
      "char_start": 22,
      "char_end": 61,
      "text": "...",
      "edges": []
    }
  ],
  "diagnostics": { "...": "..." }
}
```

开关：

```yaml
app:
  structure:
    parser:
      shadow-enabled: true
```

关闭后接口返回 404。

---

## 5. 约束

- 不写 `clause_item`；
- 不写 `document_node` 生产表；
- 不接 `rebuild()`；
- 不与旧解析器双写；
- 不替换 `ClauseItemService.split()`；
- 只新增 shadow 表（V48），不改生产表结构；
- 18 holdout、19 reference 不进 Phase 1 门禁。

---

## 6. 测试

已覆盖：

- 17 第十四条：三个真项、引用不切、无碎片；
- 20 第十五条：连续引用 `（二）（三）项`、尾段不并入（三）；
- 16 第十一条（二）3：1/2/3 与备案段分开；
- 17 第七条：原文从（二）开始，不重排为（一）；
- 16 第十二条：款/项/尾段禁止句；
- `ParserProfileTest`：同一文本换 profile，`（1）` / `①` / `第一项` 的识别差异不需要改 Java。

运行：

```bash
docker run --rm -v "${PWD}:/build" -w /build maven:3.9-eclipse-temurin-21 \
  mvn -q -pl policy-module -am \
  "-Dtest=LeaseStructureParserTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

---

## 7. 当前 shadow 结果

- 金标节点 274，Shadow 节点 274；
- 碎片 0，空节点 0，编号错位 0；
- 精确 F1 100%，结构身份 F1 100%，条内项引用解析率 100%；
- 跨条引用 0%（Phase 1 只记录边，Phase 3 再解析）。

注意：金标 v0.2 已修正数字子项类型错误，但仍与解析器同源；100% 说明实现一致，不代表独立准确率。独立证据见 `06-gold-spotcheck.md`。

## 8. Shadow 对比

```bash
python docs/phase1/01-export_clauses.py
docker run --rm -v "${PWD}:/build" -w /build maven:3.9-eclipse-temurin-21 \
  mvn -q -pl policy-module -am \
  "-Dtest=ShadowExportTest" "-Dsurefire.failIfNoSpecifiedTests=false" \
  "-Dphase1.shadow.export=true" test
python docs/phase1/02-eval_shadow.py
```

输出：

- `docs/phase1/shadow/annotations-{16,17,18,19,20}-shadow.jsonl`
- `docs/phase1/03-shadow-report.md`
- `docs/phase1/03-shadow.json`
