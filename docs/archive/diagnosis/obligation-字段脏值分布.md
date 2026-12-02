# obligation 字段脏值分布（定向排查记录）

> **状态：不属于评测流程，不是跑评测集的前置条件。**
>
> 本文是一次定向排查的留档，起因是外部评价建议"把 dept/deadline 补进上下文"，
> 需要验证那两个字段的值本身是否干净。排查对象 `obligation` **不在助手召回链路上**
> （召回只读 `clause` 和 `policy_qa`），所以本文的结论对「答得准」（目标 A）**没有直接贡献**，
> 只对「业务字段完整」（目标 B）有效。
>
> 评测标准流程与本文的关系：先跑评测拿到失败样本 → 归因指向某字段 → 才做这类剖析。
> 顺序反了，剖析就没有停下来的判据。详见 `docs/eval/README.md`。
>
> 查询时间：2026-11-25 13:15 · 只读 SQL，未改动任何数据

## 查询命令（可自行重跑）

原命令是 **Bash 写法**：行尾 `\` 是续行符。cmd 用 `^`、PowerShell 用反引号 `` ` ``，
直接照搬 Bash 版在 Windows 会被截断成两半（SQL 不完整）。下面按环境选一种。

**Git Bash（原版）**：

```bash
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm -e \
  "SELECT dept, deadline, COUNT(*) AS n, GROUP_CONCAT(id) AS ids \
   FROM obligation GROUP BY dept, deadline ORDER BY n DESC;"
```

**PowerShell（已实测通过）** —— 写一行最省事：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm -e "SELECT dept, deadline, COUNT(*) AS n, GROUP_CONCAT(id) AS ids FROM obligation GROUP BY dept, deadline ORDER BY n DESC;"
```

PowerShell 想保留多行排版，用反引号 `` ` `` 续行（**反引号后不能有空格**）：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm -e "SELECT dept, deadline, COUNT(*) AS n, GROUP_CONCAT(id) AS ids `
FROM obligation GROUP BY dept, deadline ORDER BY n DESC;"
```

**cmd** —— 续行符是 `^`；同样建议直接写一行，把上面 PowerShell 的单行版原样粘进去即可（cmd 也认双引号包 SQL）。

> 那行 `mysql: [Warning] Using a password on the command line interface can be insecure.` 是 MySQL 的常规提示，不是报错，结果照常输出。

## 原始数据

| dept | deadline | 条数 | obligation id |
|---|---|---:|---|
| 资产管理部 | （空） | 18 | 34,33,32,31,35,29,28,27,26,25,22,23,21,20,19,18,16,15 |
| 企业 | （空） | 3 | 43,41,40 |
| 董事会办公室 | （空） | 3 | 24,30,17 |
| 资产管理部 | 签约前 | 3 | 12,11,10 |
| 党委会、董事会 | （空） | 1 | 42 |
| 董事会办公室 | 申报前 | 1 | 4 |
| 董事会办公室 | 签约前 | 1 | 14 |
| 资产管理部 | 交易前 | 1 | 2 |
| 资产管理部 | 成交前 | 1 | 5 |
| 资产管理部 | 挂牌前 | 1 | 3 |
| 资产管理部 | 立项后30日内进场 | 1 | 1 |
| 资产管理部 | 续签前 | 1 | 13 |

**合计 35 行。**

## 汇总

- `deadline` 为空 **25 行（71%）**，非空仅 10 行
- `dept` 分布：资产管理部 26、董事会办公室 5、**"企业" 3**、"党委会、董事会" 1（合计 35）
- 担保政策（policy 2）的义务 id 40/41/43 全部 `dept=企业`、`deadline=空`

## 结论（仅对目标 B 成立）

**若**将来要把字段拼进上下文（这是目标 B 的改动，不是目标 A 的调优），必须先清洗。当前 71% 的 deadline 是空的，3 条 dept 填成了"企业"（不是部门名），直接补进上下文等于把脏值当事实喂给模型。

根因在 `DecomposeService:252`：部门只做二选一——含"决议/决策"→董事会办公室，否则→资产管理部；填不出"财务部"。`deadline` 的正则 `(\d+日内|\d+年内|成交前|交易前|申报前|挂牌前)` 匹配不上"担保审批前"，故为空。

## 同时查到的元数据

| 项 | 值 |
|---|---|
| clause_type | duty 16 / forbid 9 / procedure 9 / authorize 1（共 35，`revised_by` 全为 ai） |
| policy_qa | **22 行**（早先诊断记录的"空表"已不成立） |
| policy 5 三资合规管理制度 | `library_id=1`（归在资产处置库）、`expire_date=2027-11-26` |

政策5 被归进资产处置库这件事，会让单纯 `library_id` 域过滤失效——三资第13条"集体资源对外发包"仍会被当成资产处置条款召回。
