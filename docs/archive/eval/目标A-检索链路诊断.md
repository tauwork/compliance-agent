# 目标 A：让助手答得准 · 检索链路诊断

> 目标定义：**该答的答对（召回）+ 不该答的拒答（精确）**。不涉及业务字段治理（那是目标 B）。
> 创建时间：2026-11-25 · 基于 `ChatService.java` 代码事实与只读 SQL 盘点

## 一、助手实际检索链路（代码事实）

```
用户问题 q
  ├─ recall(q)     → clause 表     ：21 词白名单 + LIKE(content) + 命中数排序 → top 5
  ├─ recallQa(q)   → policy_qa 表  ：10 词白名单 + LIKE(question/answer)      → top 3
  ├─ 两者皆空       → 上一轮问题 + q 再召回一次（追问兜底）
  ├─ 拼 ctx         → clause 原文 + obligation.description/threshold + QA 问答
  └─ 生成           → DeepSeek 组织语言 / 降级念 hits.get(0) 原文
```

**关键事实**：助手只读 2 张表——`clause` 和 `policy_qa`。`obligation`、`policy_chunk`、`control_point`、`rule` 全都不进召回。

## 二、召回源盘点（已查）

| 表 | 数量 | 分布 | 谁在用 |
|---|---:|---|---|
| `clause` | 35 | P1=5, P2=4, P3=5, P4=3, P5=18 | 助手召回、义务、规则 |
| `policy_qa` | 22 | P4=3, P5=19；P1/P2/P3=**0** | 助手召回、页面问答 Tab |
| `policy_chunk` | 37 | P1=11, P2=4, P3=**0**, P4=3, P5=19 | 仅页面分片 Tab、生成 QA |

两个直接可见的漏洞：

1. **P1/P2/P3 三份政策没有任何问答对**（其中 P1 是核心资产处置办法）。问这三份政策的任何同义问法，`recallQa` 全空。
2. **P3 有 5 条 clause 但 0 个分片**——两套切分互不触发，页面看到的和助手用的不是一回事。

## 三、该查的四件事（按优先级）

### 1. 召回覆盖率 —— 白名单是天花板

`clause` 召回只认 21 个硬编码词，`policy_qa` 只认 10 个。用户问法里没有这些词 = 零命中，降级模式直接答"未检索到"。

- 已建评测集 `golden-set.json` 的 41 条里，`synonym`(5) + `colloquial`(4) 共 9 条专门测这个
- **状态：待测**（跑一次基线就知道命中率）

### 2. 排序质量 —— 命中数 ≠ 相关度

问"能不能不进场"，第14条（挂牌价）同时含"进场"+"转让"得 2 分，讲豁免的第8条只有"转让"得 1 分，被挤下去。降级模式念 top1 = 答非所问。

- 评测集 `B01`、`M01` 专测
- **状态：待测**

### 3. 域与时效过滤 —— 检索层没有任何闸

- 无 `library_id` 过滤 → 问担保时三资制度第13条"对外发包"混入（P5 的 library_id=1，即使加过滤也有坑）
- 无 `expire_date` 过滤 → 过期政策仍当现行依据念
- 无相关度阈值 → 5 条全塞给模型，判断责任外包给 LLM

- 评测集 `cross_domain`(6) + `refuse`(5) + `trap`(3) 共 14 条专测
- **状态：待测**

### 4. 上下文拼装 —— 召回对了也可能答错

`ChatService` 拼 ctx 时把 5 条 clause + 3 条 QA 全塞进去，没有重排、没有逐条引用标记。多意图问题（M01）只召回到片段，不做证据融合。

- 评测集 `multi_intent`(3) 只评"是否召回齐"，不评推理（推理属生成质量，另设人工抽检）
- **状态：待测**

## 四、下一步

**跑基线，别继续查表了。** 41 条评测集已经覆盖上面四类，`run_eval.py` 只发 chat 请求、只看 sources，输出 recall@5 / top1 / 拒答率 / 域污染次数。

```bash
python3 docs/eval/run_eval.py --out docs/eval/run-baseline.json
```

跑之前先把模型切到降级模式（sources 同源、零成本）。拿到基线后，每个改动都能说"从 X 到 Y"，而不是靠 eyeball。

## 五、与目标 B 的边界

| | 目标 A：答得准 | 目标 B：字段完整 |
|---|---|---|
| 对象表 | `clause` / `policy_qa` | `obligation` / `clause_type` / `dept` / `deadline` |
| 判据 | 召回率、拒答率、域纯度 | 字段填充率、值合法性 |
| 现状 | 已建评测集，未跑基线 | 已查脏值（71% deadline 空），见 `docs/diagnosis/obligation-字段脏值分布.md` |
| 关系 | obligation **不进召回链路**，其字段质量对 A 无直接影响 | 独立课题 |

上一轮查 obligation 属于目标 B。要继续做 A，从跑基线开始。

> **注意**：那份脏值报告是**定向排查记录**，不是跑评测集的前置条件，也不在 `docs/eval/` 里。
> 标准流程是先跑评测、再按失败样本归因，顺序见 `docs/eval/README.md`。
