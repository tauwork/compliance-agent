# `expected/` —— Java 单测可直接吃的黄金期望值

这个目录让 **Java 单测验判分时不需要跑 Python**。
`mvn test` 不该依赖 `python`，而本项目连 `mvn` 都还没跑起来——所以期望值必须以数据形式落盘。

```
docs/eval/fixtures/expected/
  edge-cases.expected.json        10 条边界用例 + 2 条合成用例（manual / precondition）
  sample-cases-3.expected.json    3 条正向用例
  empty-coverage-cases.expected.json  2 条零覆盖用例（禁源/字段/条号全不配 ⇒ null 不是 0）
  README.md                       本文件
```

---

## 1. 怎么生成

```bash
python docs/eval/fixtures/gen_expected.py
```

只读两个输入：`docs/eval/fixtures/*-cases.json` + `docs/eval/golden-set-v3.json`。
`gen_expected.py` 的 `FIXTURES` 里登记了几份 fixture，就产出几份 `.expected.json`
（目前三份；`synthetic` 只加给 `edge-cases.json`）。
输出通过 `run_eval.py` 的 `judge_case()` 真实算出来——**它是 oracle，不是第二份实现**。

**不要手写这些文件。** 手写的期望值等价于「把作者当时的理解固化成断言」；一旦理解偏了，
断言与实现一起错、互相印证，测试永远是绿的。

## 2. 契约（Java 单测必须按这个比）

> **`expected` 里出现的键，Java 判分输出必须逐键相等；`expected` 里没有的键不受约束。**

这条契约是「排除耗时」能靠删键实现的前提——Java 侧不需要也学会排除规则。

**`synthetic[].expected` 用同一套规则，没有例外。** 不要给合成分支另写一套比较逻辑——
两套规则迟早会被混用，而混用的那一刻不会报错。合成分支的两项各自带一句 `_verifies`，
说明「这一项在验什么、改哪里会让它变红」。

比较规则（与 `diff_reports.py` 的 `cmp()` 一致，必须照抄）：

| 情形 | 判定 |
|---|---|
| 两边都缺该键 | 通过 |
| 两边都是 `null` | 通过 |
| 一边 `null` 一边有值 | **FAIL** |
| 一边 `bool` 一边非 `bool` | **FAIL**（`True` vs `1`） |
| 两边数值（非 bool） | `|a-b| <= 1e-9` |
| 字符串 / 列表 / 字典 | 递归；**列表顺序敏感** |

`null` 与 `false` 必须判为不同，这是整份对账的地基：`null` = 本题不适用该口径，
`false` = 测了、没通过。Java 侧把 `Boolean` 写成 `boolean` 之后两者塌成一个值，
而报表上每个数字看起来都合理。

## 3. 排除了什么，为什么

逐键排除清单在文件里的 `_excluded` 字段，**排除必须有名单，不能靠"大概不算"**。

| 键 | 原因 |
|---|---|
| `records[].clientMs` | 客户端耗时。Java 侧来自真实 HTTP 观测，与 fixture 假时间不可能相等 |
| `records[].timings` | 服务端分段耗时，同上 |
| `records[].attempts` | 采集侧透传的观测原样（内含 `clientMs` / `serverTimings`），不是判分产出；其计数后果已由 `summary_a.latency.*.n` 覆盖 |
| `records[].repeat.client_ms_values` | 耗时序列 |
| `records[].sources` | 输入回显。可判定后果已由 `sources_returned` / `sources_distinct` / `duplicate_count` / `top1` / `polluted` / `forbidden_hits` 覆盖 |
| `records[].answer` | 输入回显。全文完整性已由 `field_hits` 与 `invalid_citations` 间接锁定（见下） |
| `summary_a.latency.*.{mean,p50,p90,p95,max}` | 分位数与均值是时间。**同块内的 `n` 保留**——它是计数，确定性可比 |
| `provenance` | `git_commit` / 时间戳 / `base_url`，不属于判分口径 |

形状规则（不逐键列）：latency 统计块 `{"n","mean","p50","p90","p95","max"}` 只保留 `n`。

**为什么 `answer` 可以排除而不损失断言力**：`D03` 的答案 8517 字符，决定性内容（`'80万元'`、`'第9条'`）
都在第 8192 字符之后。若判分读到截断版，`field_hits` 与 `invalid_citations` 会同时变——
`docs/eval/fixtures/check_answer_truncation.py` 有实测。所以「全文有没有落全」由这两项间接锁住，
不需要在期望值里重复一份 8.5KB 文本。

## 4. 什么时候必须重新生成

三个触发条件，任一成立就要重跑 `gen_expected.py`：

1. **判分公式改了** —— `run_eval.py` 里 `judge_case` / `_rank_metrics` / `_rate` / `_mean` /
   `retrieval_metrics` / `answer_metrics` / `latency_stats` / `aggregate` 任一处变动
2. **golden 改了** —— `golden-set-v3.json` 的任何字段（含 `expect_sources`、`forbid_sources`、
   `expect_fields`、`precondition`）
3. **fixture 改了** —— `edge-cases.json` / `sample-cases-3.json` 的观测或 `_expect`

文件头记录了 `_golden_sha256` 与 `_cases_sha256`。**两者对不上当前文件，说明期望值已过期**，
Java 单测应在启动时断言这两个 sha，不匹配就直接失败——否则你会拿一份过期的 oracle 去验新实现。

## 5. ⚠ 绝对不要拿 Java 自己的输出回填 expected

那等于没有断言：实现错 → 输出错 → 期望值照抄错 → 测试绿。

同理，期望值也不能「跑一遍 Java 看差在哪，然后把差的地方改成 Java 的值」。
**差在哪，就是 bug 在哪**，要改的是 Java，不是 expected。

（这条和 `docs/current/判分口径-移植规格.md` 里「回填的断言永远通过，等于没有断言」是同一件事，
写在这里是为了拦住下一个人。）

### 文档与代码冲突时

规格文档与代码冲突，一律以**代码**为准，并立刻回来修文档。
**判断"哪个是对的"的方式是跑一遍代码看实际行为，不是重读文档确认文档**——
这一方向最危险：照文档改代码，会把本来正确的实现改错，而且改完文档与代码"一致"了，
看起来问题解决了。

## 6. Java 单测怎么用

```java
// 1) 输入：cases 文件（含 golden 的 id）+ golden
Fixture fx = mapper.readValue(Path.of("docs/eval/fixtures/edge-cases.json").toFile(), Fixture.class);
Golden  g  = mapper.readValue(Path.of("docs/eval/golden-set-v3.json").toFile(), Golden.class);

// 2) 期望值
Map<String,Object> exp = mapper.readValue(
        Path.of("docs/eval/fixtures/expected/edge-cases.expected.json").toFile(), Map.class);

// 3) 先验 sha，过期就红（比"数字不对"更早、更好定位）
assertEquals(exp.get("_golden_sha256"), sha256(goldenPath));
assertEquals(exp.get("_cases_sha256"),  sha256(casesPath));

// 4) 逐条比：expected 里有的键，判分输出必须相等
for (Fixture.Case c : fx.cases()) {
    CaseResult got = judge.judge(g.byId(c.id()), c.observations());
    assertSubset(exp.records.get(c.id()), got, "records[" + c.id() + "]");
}

// 5) 聚合层同样比
assertSubset((Map<?,?>) exp.get("summary_a"), aggregate(all), "summary_a");

// 6) 合成用例（manual / precondition 两个分支不在 golden 内，只能这样喂）
for (Synthetic s : exp.synthetic()) {
    assertSubset(s.expected(), judge.judge(s.case(), s.observation()), "synthetic:" + s.branch());
}
```

`assertSubset(expected, actual)` 的语义就是第 2 节的契约：只比 expected 里出现的键，
但**一旦出现就必须逐键相等**，且遵守第 2 节的 `null` / `bool` 规则。

## 7. 与 `diff_reports.py` 的分工：两条路都要过

| 路径 | 输入 | 依赖 Python | 用途 |
|---|---|---|---|
| **本目录的 expected** | fixture + golden | 否（已落盘） | Java 单测的日常回归，`mvn test` 里跑 |
| `docs/eval/fixtures/diff_reports.py` | 两份**真实报告**（Python 出的 vs Java 出的） | 是（Python 侧出报告时才需要） | 双向交叉验证，端到端 |

两条路覆盖的层不同：expected 验「判分函数逐题输出」，`diff_reports` 验「整份报告逐字段含
provenance 口径」。**两者都要过，只过一条不算通过。**

## 8. 生成后必跑

```bash
python docs/eval/fixtures/gen_expected.py                    # 重新生成
python docs/eval/fixtures/check_replay_parity.py             # 等价性 + 手算预期，期望 exit 0
python docs/eval/fixtures/check_answer_truncation.py         # 截断证据，期望 exit 0
python docs/eval/fixtures/check_null_vs_zero.py              # null≠0 的负向变异证据，期望 exit 0
git diff --stat docs/eval/fixtures/expected/                 # 看期望值到底变了什么
```

`git diff` 那一步是给人工看的：**正常情况下除了 `_generated_at` 与两个 sha 之外不应有任何变化**。
若出现了数值变化，说明判分口径动了——那正是需要用 `docs/current/判分口径-移植规格.md`
逐条核一遍的时刻，而不是直接提交。

## 9. 已知空洞：subset 契约买来的东西，和它遮住的东西

第 2 节的契约是「`expected` 里出现的键必须逐键相等，没出现的键不管」。这让 Java 侧能
渐进对齐、不必一次把所有键都补上。代价是单向的、不可见的：

> **`expected` 里缺一个键，就等于那个键永不被验证，而测试仍然全绿。**

「测试通过」不等于「被测了」。这两件事在报告上长得一模一样——都是 `mvn test` 的绿色，
都是 0 个 FAIL。差别只在于一个是「算对了一遍」，另一个是「根本没算」。

所以每次**新增一个指标、新增一个分组维度、或改动 `gen_expected.py` 的 `EXCLUDED` /
`STATS_KEYS`**，都必须回头确认 `expected` 里确实有它，并且是**非空**的。补法只有一条：
去 `check_replay_parity.py` 或 fixture 里造一个能触发它的样本，重新生成，然后**看那个键
的 n 大于 0**。

### 已经踩过一次的具体案例

先把行集说清：`rec["attempts"]` 不是「每次 run 一条」，而是 **`run.turns` 展平后的每 turn 一条**
（`judge_case` **L352-360**，每条带 `run` / `turn` / `status` / `serverTimings`）。
`_latency_group()` 读的就是这些行的 `status` 与 `serverTimings`（**L577/L580**），
`by_rerank` / `by_mode` / `by_gate` 也从这些行的 `retrievalMode` / `mode` / `gateReason` 分组。

fixture 当时的状态是：服务端耗时只写在了 **run 层**的 `timings` 上，turn 里没有 `serverTimings`。
于是 `_latency_group()` 取到的全是 `None`，结果：

- `latency.server_chat_success.n == 0`
- `latency.retrieval_success.n == 0`

而**所有断言、所有等价性检查、所有手算预期当时全绿**——subset 契约下这两项的 `n` 是 `0`，
`0 == 0` 通过；`by_*` 里也照样有 key，只是每个块里没有可比数字。也就是说，
「按 `status=success` 统计服务端 chat 耗时」和「统计 retrieval 耗时」这两条 Java 代码路径，
**在 golden 里零覆盖，而测试是绿的**。

修法是**补 fixture**（给 11 个 turn 都补上 `serverTimings`），不是放宽断言、也不是让
`_latency_group` 回退去读 run 层的 `timings`——后者会让「turn 级」这个口径凭空消失。

这个洞不是靠加断言发现的，是靠人肉去看 `by_rerank` 下面除了 key 什么都没有才发现的。
**发现方式本身也要记下来**：如果只有「跑测试」这一条路，这种洞永远不会被找到。

### 怎么主动找这类洞（而不是等它自己暴露）

顺手可做的三件事，都不需要写代码：

1. **数 `by_*` 的分组块里有没有数字。** 只有 key、`n` 全是 0，就是洞。
2. **数 `_COVERAGE_NONE_KEYS` 涉及的那 16 个键在 expected 里是不是全都出现过。**
   没出现 = 没验；出现了但恒为 `null` = 那一支的 `null` 语义没验过。
3. **拿 `definitions` 里的指标名单去 diff `summary_a` 的键。** 名单里有、expected 里没有的，
   逐条问一句「它是被 `EXCLUDED` 排掉的，还是根本没人算」。

### 曾经的两个洞：已用成对样本闭合（2026-02）

补题前对 `edge-cases.expected.json` 的实测是：

```
cross_domain_leaks      = 0        # 有数，但恒为 0
forbid_coverage         = '1/8'    # 只有 M02 配了 forbid_policy_contains
forbidden_source_hits   = None     # ← null，不是 0
forbid_source_coverage  = '0/8'    # ← 没有任何一题配了 forbid_sources
各 record 的 forbidden_hits：8 题全是 []
```

两个洞：「`forbid_sources` / `forbidden_hits` 整条分支零覆盖」（`run_eval.py` L443-449 里的
`candidates()` 展开 `alt`、`source_matches()` 要求 `clauseNo` 全等、拼 `f"{policy}·{clauseNo}"`
三件事一行都没被验过，而 golden 里配了 `forbid_sources` 的题有 28 道）；以及「`polluted` 的
**非空**路径零覆盖」（M02 只验了「配了但没泄漏」）。后果是：**Java 侧把 `forbidden_hits` 恒返回
空列表也能全绿。**

现在用 **`Q02A` + `Q01A` 一对**闭合，两题**必须成对存在**，缺一不可：

| fixture | 返回的禁入政策源 | `polluted` | `forbidden_hits` |
|---|---|---|---|
| **Q02A** | `资产处置监督管理办法·第12条`（`forbid_sources` 配的是 第14/15条） | 非空 | **空** |
| **Q01A** | `资产处置监督管理办法·第14条`（正是 `forbid_sources` 里的一条） | 非空 | **非空** `["资产处置监督管理办法·第14条"]` |

- 只有 Q02A：能证明「两条规则不是同一条」（`polluted` 只看 policy 子串，`forbidden_hits` 还要 `clauseNo` 全等）；
- 只有 Q01A：能证明 `forbidden_hits` 真的会产出非空、且拼接格式对；
- **两个都在**，才能证明「把 `polluted` 与 `forbidden_hits` 抽成共用 helper」这个重构会挂。

共用 helper 之后会怎样，已实测（把 `source_matches` 改成只比 policy 子串再重跑）：
`Q02A` 的 `forbidden_hits` 从 `[]` 变成 `['资产处置监督管理办法·第12条']` ⇒ **Q02A 变红**；
`Q01A` 也会多出一条 `·第8条`。所以 `Q02A._verifies` 里写的就是这句：**把 `polluted` 与
`forbidden_hits` 抽成共用 helper，本项会变红。**

聚合层现在两个方向都有值，不再有「恒空也能绿」的路：

```
cross_domain_leaks     = 2         # 两题都有泄漏
forbid_coverage        = '3/10'
forbidden_source_hits  = 1         # ← 1，既不是 null 也不是 0
forbid_source_coverage = '2/10'
```

### 补题后曾开过的小口子：已用第三份 fixture 闭合

`forbidden_source_hits` 从 `null` 变成 `1` 之后，就没有任何 fixture 处在「一题都没配禁源」的
状态了 ⇒ `zero_coverage_metrics()` 里 **`_COVERAGE_NONE_KEYS` 那 16 个键返回 `null`** 的分支
（L741）一度两个 fixture 都没样本。后果很具体：**Java 若在零覆盖时返回 `0` 而不是 `null`，
它和「测了、零缺陷」在报表上长得一样，但结论相反**——这是本项目最贵的一种假绿。

闭合方式：新增**独立**文件 `empty-coverage-cases.json`（`Q04A` + `Q03A` 两题），
**不塞回 `edge-cases.json`**——塞回去就让 `forbidden_source_hits` 重新变 `null`，`Q02A`/`Q01A` 白补。
两题的条件是：`forbid_policy_contains`、`forbid_sources`、`expect_fields` **全都不配**，
且答案里**不含条号**，于是下面这批键全部取 `null`：

```
cross_domain_leaks = None          forbidden_source_hits = None
answer.refusal_accuracy = None     answer.citation_precision = None
answer.field_accuracy = None       zero_source_on_refuse = None
forbid_coverage = '0/2'            forbid_source_coverage = '0/2'
```

`zero_coverage_metrics` 现在实测点名 **8 项**，一个不漏：

```
['zero_source_on_refuse', 'cross_domain_leaks', 'forbidden_source_hits',
 'forbid_coverage=0/2', 'forbid_source_coverage=0/2',
 'answer.refusal_accuracy', 'answer.citation_precision', 'answer.field_accuracy']
```

两点值得记：

1. **`field_accuracy` 要 null，只能「全都不配」。** 它是 `field_hit / field_total` 加权比，
   只要有**任意一题**配了 `expect_fields`，聚合就不是 null。所以「让其中一题不配」做不到，
   必须全不配——聚合层的 null 分支只认「分母为 0」，不认「大部分题没配」。
2. **两题都是 recall 题、且都不配禁源**，于是 `n_refuse = 0`，`zero_source_on_refuse`
   与 `answer.refusal_accuracy` 也一起变 null。这两个是**意外收获**：它们同样是
   「没有题可测 ⇒ null，不是 0」的样本。

### 负向变异：证明这条约定真的被钉住（不是只在文档里写着）

`check_null_vs_zero.py` 做的就是这个，实测输出：

```
基线       8 项点名，5 个键为 null
变异 A     把 null 改成 0 并重算点名册 ⇒ 8 → 3，掉 5 项
变异 B     与 expected 对账 ⇒ 5 处 null-mismatch（+1 处点名册列表不同）
反证       未变异时对账 0 处失败
```

**变异 A 里「重算点名册」这一步是关键**：点名册的判据就是「值为 None」。改完值却不重算，
等于拿旧名单证明新结论，变异实验会假通过——我第一次写这个脚本就踩了，跑出来
`8 → 8，掉了 0 项`，看着像「约定没用」，实际是脚本自己没重算。

两处拦截点分工明确：`zero_coverage_metrics` 是**给人看的点名册**，`diff_reports` 的
`null-mismatch` 是**给 CI 看的红线**。写错成 `0` 时两处都会响 —— 不是靠某个人记得。

### 因此本目录不提供的东西

- **不提供覆盖率数字。** 没有一个 `expected` 键的总数可以拿来当分母，因为分母本身是手写的。
- **不提供「新增指标时自动提醒」。** 这是流程约束，写在纸上只能靠人执行。
- **不保证 `EXCLUDED` 里的键是对的。** 排除清单是人工判断，第 3 节给的 6 条是当时能想到的
  全部；想到第 7 条之前，那一条就是空洞。

## 10. 第一版对账的失败分类手册

> 守库拿到一堆 FAIL 时，第一件事是**按签名归类**，而不是逐条看。逐条看会在 400 个键里迷失，
> 而且容易得出「大部分都对，就差一点」的错觉——那个错觉正是把错数字放行的开始。

归类还带来一个反直觉的好处：**先数条数**。如果某个签名一口气覆盖了 200 条 FAIL，那不是 200 个
bug，是 1 个 bug。反之，如果 7 个签名各占三五条，那是 7 处独立偏差。**条数分布比失败内容更早
告诉你该先修哪里。**

| # | 你看到的签名 | 最可能的单点原因 | 去核哪里 | 处置 |
|---|---|---|---|---|
| 1 | 成片的 `null-mismatch`，且集中在 `refused` / `satisfied` / `verified` / `hit_at_5` / `timeout` 这类布尔字段上；一侧 `null` 一侧 `false` | Java 用了原始 `boolean`，把「不适用」压成了 `false` | 移植规格 **结论 1**（装箱类型）；`judge_case` 里所有 `None` 与 `False` 分叉赋值的地方 | 改 `Boolean` / `Double`，不要反过来把 Python 的 `None` 改成 `False` |
| 2 | 只有 `polluted` / `cross_domain_leaks` 与 `forbidden_hits` / `forbidden_source_hits` 两组红，其余（含 `recall_*`、`mrr`）全绿 | 这两项**不是同一个匹配规则**，被 Java 合并成一个了：`polluted` 只做 `policy` 子串匹配（`forbid_policy_contains`，**不看** `clauseNo`），`forbidden_hits` 才走 `source_matches()`（`policy_contains` 子串 **且** `clauseNo` 全等），还要展开 `alt` 替代项 | `run_eval.py` **L430-432**（`polluted`）与 **L443-449**（`forbidden_hits`）；`source_matches` **L194**、`candidates` L199 | 别抽公共 helper。把 `polluted` 也走 `source_matches` ⇒ `polluted` 系统性少报（条款号不等就漏），而 `forbidden_hits` 是绿的——这种「一半红一半绿」正是共用 helper 的指纹 |
| 2b | 上述两项里只有 `cross_domain_leaks` / `forbidden_source_hits` 红，且形态是 `null` vs `0` | 这两项是**计数**，且**没配禁源时必须给 `null` 不是 `0`**（进了 `_COVERAGE_NONE_KEYS`）。`forbid_coverage` / `forbid_source_coverage` 的分母是「配了的题」，不是全部题 | `run_eval.py` **L532-537**；`_COVERAGE_NONE_KEYS` L727-731 | 先按签名 1 处理（装箱类型）；若已是 `Integer` 那包装类，再查分母是不是写成了全量 |
| 3 | 只有 `failure_secondary` 一个字段错位（差一位、或整段缺失） | 阶段 7 / 8（`polluted` / `failure_secondary` 的赋值）在 Java 里被排到了 `precondition` 覆盖**之前** | 移植规格 **结论 2**（阶段序）；`judge_case` L317-477 的赋值顺序 | 严格按 §3 执行序重排；`failure_secondary` 必须在 `failure_reason` 被覆写为 `not_verified` **之后**才写 |
| 4 | `ndcg_at_5` 差在**第 4 位小数**（`1e-4` 量级），其他全绿；且不是全差，是少数样本差 | 舍入没复现对。Python 是 `round(dcg/idcg, 4)`，**在 binary double 上做 half-even**。Java 有两个坑：① 用 `Math.round`/`HALF_UP`（模式不对）；② **模式标了 `HALF_EVEN` 但用 `BigDecimal.valueOf(d)` 构造**——`valueOf` 走 `Double.toString`，拿到的是十进制短串，在 4 位上恰好是精确中点，于是 HALF_EVEN 反而进位 | 移植规格 **§4.2「精度口径」**；`_rank_metrics` **L250** 与 **L236** | 只认 `new BigDecimal(d).setScale(4, RoundingMode.HALF_EVEN)`（**用 double 的精确二进制值构造**）。验收按 §4.2 那张表逐个断言 `0.12315 / 0.12305 / 2.5e-4`，三个都要对上——只测一个能过、写错 `valueOf` 也能过。**不要以为 Java 多保留精度更「准」**：Python 是 oracle，多留一位就是错 |
| 4b | `ndcg_at_5` 差得**远比 1e-4 大**，且几乎每条样本都差 | 才是算法错（`pending` 消耗循环、IDCG 截断到 5、二值相关度） | 移植规格 §4 nDCG 行；`_rank_metrics` **L238-246** 的 `pending` 循环与 IDCG | 顺手排除一个常见猜测：**`float` 而非 `double` 只会造成 `2e-8` 量级误差**（实测），永远到不了 `1e-4`。差到 `1e-4` 就别往精度方向查 |
| 4c | `ndcg_at_5` / `mrr_at_5` 差在 **`1e-8`~`1e-9`** 量级（贴着 `diff_reports.py` 的容差） | 这才是**真·精度**问题：中间变量用了 `float`、`Float[]` 数组、或 `float` 累加后再转 `double` | 移植规格 §4.1/§4.2；所有 `double` 累加点 | 把 `float` 全改 `double`。**这一行是第 4/4b 两行的反向指引**：差 `1e-4` 是舍入构造问题（别查精度），差 `1e-8` 才是浮点宽度问题（实测 `float` 误差上限 `1.9e-8`），差得更大就是算法错 |
| 5 | `mrr_at_5` **系统性偏低**（不是差一点，是普遍小一截），`hit_at_5` 却对 | 用了**均值**而不是**最小值**——多组时把各组的 first-rank 做了平均（`mean(1/rank)`），而口径是 `1/min(rank)` | `_rank_metrics` **L235-236**（`in_topk` 过滤 + `min(in_topk)`），移植规格 §4 MRR 行 | 改回 `min`。这个错很隐蔽：**单组样本上 `mean(1/r)` 与 `1/min(r)` 恒等**，而 52 道 dev recall 题里 49 道只有一个必中组——所以单组 fixture 全绿也不能说明这里对。判断方向：偏低⇒用了均值；**偏高**则是 `min` 之前漏了 `in_topk` 过滤（把 5 名外的命中也算进来了，此时本该是 `0.0`） |
| 6 | `hit_at_5` **只比** `recall_any` 低一点点，且丢分**全部集中在「只有 rank=5 那一条能救回来」的题**上 | 边界/基址错：`rank` 用了 0-based，或写成 `< K_RANK`（排除了第 5 名） | `_rank_metrics` **L226**（`enumerate(sources, 1)`）与 **L233**（`r <= k`）、`K_RANK = 5` **L208** | 统一 **1-based、`<= 5` 含端点**。注意：动 `rank` 起始值会连带改 `dcg` 的折扣分母 `log2(idx+1)`，两者必须同批重算 |
| 6b | `hit_at_5` 普遍低于 `recall_any`，差额分布**不**集中在 rank=5 | **可能不是 bug。** `hit_at_5` 是限 top-5 的命中，`recall_any` 是不限排名的命中（`group_satisfied` 遍历全部 `sources`），结构上恒有 `hit_at_5 <= recall_any` | `recall_any` **L398-399**；`hit_at_5` **L232-233**（`def hit`）与 **L248**（`hit(5)` 调用） | **先别改。** 拿 expected 里那条真实值逐题核：若每题的 `hit_at_5` 都对，那这个"差额"就是口径本身，去"对齐"它等于把正确逻辑改错 |
| 7 | 出现了**空的** `by_rerank` / `by_gate` / `by_mode` 分组（`{}` 或者只有 key 没有 `n`），而 Python 侧有内容 | turn / attempt 上的分组键没填：`serverTimings` 挂在 attempt 层而 `_latency_group` 读 turn 层，或 `mode` / `gateReason` 在搬运时丢了 | 移植规格 **§4.4** 两个 block 的行集；`_latency_group` L567-583、`_attempt_rows` L555-564 | 补 turn 层的 `serverTimings`，**不要**去改 `by_*` 的生成逻辑让它容忍空 |

### 归类之后、动手之前

1. **先确认失败的键在 `expected` 里是「真存在」还是「本该存在」。** 如果某个键的 FAIL 是
   `expected` 写了值、Java 出了别的，那是移植 bug（上表 7 条）。如果某个键**压根不在
   `expected` 里**，那不是 FAIL 而是第 9 节的空洞——加断言不会让它出现，得先补 fixture。
2. **一次只改一类签名，改完重跑全绿再动下一类。** 两类一起改，就无法判断新出现的 FAIL
   是改错了还是被前一处掩盖的旧错显形了。
3. **任何「把 Java 的输出改成 expected」的念头都要当场掐掉。** `expected` 的唯一来源是
   `gen_expected.py` 调 `judge_case()`，第 5 节已写明。一旦反向回填，这套 golden 就退化成
   「记录 Java 现在怎么算」，从此不再有对账能力——而且退化那天不会报错。
