# Phase 0 · 结构金标标注规范（v0.1）

> 状态：Phase 0 交付物 3/6  
> 范围：政策 16、17、20；18 为 holdout，19 为 reference。  
> 约束：本批金标只标结构，不标 role / norm / rule。

---

## 1. 坐标系

- 原文：DB 中 `clause.content`；
- 归一化：仅把 `CRLF` / `CR` 统一为 `LF`；
- `char_start/char_end`：归一化后 `clause.content` 的半开区间；
- 不变式：

```text
clause.content.substring(char_start, char_end) == node.text
```

- 不允许先 `trim()` 再记偏移；
- `source_char_*` 由摄取层换算，不手标；
- `DocBlock` 现状没有 bbox，本批金标不依赖 bbox。

---

## 2. 节点类型

| node_type | 含义 | 示例 |
|---|---|---|
| `PARAGRAPH` | 款/段 | 条下未编号段落 |
| `ITEM` | 项 | （一）（二） |
| `SUBITEM` | 目 | 1. 2. 3. / （1） / ① |
| `SENTENCE` | 句 | 无编号独立句；本批可选 |
| `TABLE` | 表格 | 附件表；本批可选 |
| `NOTE` | 注释/脚注 | 注：……；本批可选 |

**REFERENCE / PROVISO 不是节点类型，是边类型。**  
引用和但书不参与切树，不生成 `document_node`。

---

## 3. 标注字段

每行一个 JSON 对象：

```json
{
  "policy_id": 16,
  "clause_id": 314,
  "clause_key": "16:第12条:1",
  "clause_no": "第十二条",
  "node_key": "16:第12条:1/i2",
  "parent_key": null,
  "node_type": "ITEM",
  "level": 1,
  "marker": "（一）",
  "marker_seq": 1,
  "seq": 2,
  "char_start": 22,
  "char_end": 61,
  "text": "……",
  "edges": []
}
```

字段说明：

- `node_key = clause_key + "/" + 局部路径`；
- `parent_key`：子项指向父项；根节点为 `null`；
- `marker`：原文标记，如 `（一）`、`1.`；
- `marker_seq`：原文编号数值；
- `seq`：同级/全局顺序；
- `char_start/char_end`：相对归一化 `clause.content`；
- `text`：必须等于 `clause.content[start:end]`；
- `edges`：引用/但书边。

---

## 4. 边

```json
{
  "edge_type": "REFERENCE",
  "target_text": "（三）",
  "from_char_start": 10,
  "from_char_end": 13,
  "to_node_key": "16:第12条:1/i4",
  "status": "RESOLVED"
}
```

规则：

- `REFERENCE`：文内引用；
- `PROVISO`：但书/例外；
- `EXCEPTION`：例外集合；
- `DEFINITION`：定义；
- `status`：`RESOLVED / UNRESOLVED`；
- `from_char_*` 相对父节点 `text`，用于区分同一段多处引用；
- 引用不生成新节点。

---

## 5. 切分规则

1. 行首 `（一）` → `ITEM`；
2. 行首 `1.` / `（1）` / `①` → `SUBITEM`；
3. 非标记行：
   - 如果上一行以 `。；;！？` 结束，则开新 `PARAGRAPH`；
   - 否则视为当前节点的续行；
4. 空行结束当前节点；
5. 引用/但书只记边，不切树；
6. 不因为“应当/不得/可以”切边界；情态动词属于 Phase 2 语义层。

---

## 6. 本批金标的限制

- 本批是**机器辅助金标草稿 v0.1**，不是人工终稿；
- 关键条款需要人工抽检后再冻结：
  - 16 第十一条、第十二条、第十五条、第二十一条；
  - 17 第七条、第十四条、第二十三条；
  - 20 第五条、第九条、第十五条、第二十一条；
- 18 是 holdout，19 是 reference，均不进入 Phase 1 门禁；
- “政策 16 不得套到集体企业”是适用性负例，放在 `applicability-holdout`，不进结构金标。

---

## 7. 质量检查

- [ ] `clause.content.substring(char_start, char_end) == text`；
- [ ] `node_key` 带 `clause_key`，重复条号不撞键；
- [ ] 无空节点；
- [ ] 无 `项、第` / `项的情形处理` 碎片；
- [ ] 引用/但书边 `from_char_*` 在父节点 text 范围内；
- [ ] 18/19 不进入指标。

---

## 8. 复现

```bash
python docs/phase0/02-gold-set/build_gold.py
python docs/phase0/03-eval_phase0.py
```

本脚本只读 DB 和现有解析结果，不写业务库。
