# 当前文档与清理清单（定稿）

> 定稿日期：2026-12-02
> 本文是 current 文档索引，也是工作区清理边界的唯一清单。
> 原则：**历史方案只归档，当前只保留一套代码、一份数据快照、一套 E1–E6 口径。**

## 1. 当前冻结事实

- 数据库：`pcm_p0`，清洗后快照；
- 政策：6（5 个非归档 + 1 个 archived）；
- clause：39；chunk：60，其中 enabled 39；
- 有效 QA：20；隔离 QA：20；embedding：39；
- Golden：`docs/eval/golden-set-v3.json`，sha `f2b3c1d302c85832`；
- 当前矩阵：E1–E6，统一 `QA=false`、`LLM=false`；
- 当前没有 BM25/BM25F/Lucene 实现；
- `audit_p0_eval_quality.py` 与 `/api/search/verify` 已通过。

历史 E0、旧 60 题、旧门禁结论只在 `docs/archive/` 中用于追溯，不参与当前比较。

## 2. current 文档

| 文档 | 用途 |
|---|---|
| `检索层-实施状态.md` | 当前实现、数据快照、运行约定 |
| `检索层-评测矩阵.md` | 当前 E1–E6 定义、指标、执行入口 |
| `检索参数登记表.md` | 当前参数、默认值、配置快照 |
| `评测环境复现手册.md` | 同事 clone 后的构建、数据与验收步骤 |
| `问题清单.md` | 后续待修复问题清单，禁止因历史归档而删除 |

配套目录：

- `docs/eval/`：当前 golden、跑分器、统一实验入口、耗时对比，纳入版本控制；
- `docs/prompts/`：当前 prompt / precheck 说明；
- `docs/archive/`：仅历史追溯，不作为当前操作依据，随仓库入库；
- `docs/testdata/`：摄取测试数据。

## 3. 已完成的清理（不再恢复）

### 已删除的历史产物

- 旧 `run-b-*.json/.log`、baseline/fallback/parity 结果；
- 旧 E0 结果；
- 旧 HTML 报告、`llm-qa-e5.md`、`e5.out/e5.err`；
- p0-setup 的 backfill/dry-run/vite 日志；
- 根目录 `debug.log`；
- `scripts/__pycache__`；
- 旧实验脚本 `run_llm_evals.ps1`、`run_timing_evals.ps1`；
- 旧 LLM 对照脚本 `compare_llm.py`。

### 已归档的历史方案

以下统一在 `docs/archive/`，不再作为 current 操作依据：

- `检索层-POC方案.md`、`检索层-POC-实施记录.md`；
- `整体迁PG实施方案.md`；
- `数据库整体选型报告-PostgreSQL与MySQL.md`；
- `P0评测环境与P1交接.md`；
- `政策库问答链路改造-P0-1至P0-3方案.md`；
- 历史评审文档、B1a 方案、旧 ER 图、知识库差距手册/用例；
- `diagnosis/`、`eval/目标A-检索链路诊断.md`、`eval/p0-setup/`；
- `政策知识库逻辑讲解-*`。

### 已保留并迁移的当前资产

- `docs/eval/golden-set-v3.json`、`run_eval.py`、`compare_latency.py`、`run_e1_e6.ps1`、README、报告模板；
- `docs/current/问题清单.md`（后续修复输入，未删除）；
- `scripts/audit_p0_eval_quality.py`、`repair_p0_eval_quality.py`；
- 模型下载/转换、检索预检与验收脚本。

## 4. 已确认的删除/归档（2026-12-02 执行）

| 项目 | 结果 |
|---|---|
| 旧迁移工具 | `migrate_mysql_to_pg.py`、`verify_pg_parity.py`、`backfill_chunk_clause.py` 已归档到 `docs/archive/scripts/` |
| 本机旧启动脚本 | `start-baseline-backend.*`、`start-web-baseline.*`、`start-web-main.*`、`rebuild-local.*` 已删除 |
| `scripts/start-all.sh` | 已删除；快速启动统一使用 `docker compose`，TEI 通过 `--profile search` 启动 |
| `ChunkingShowcaseTest.java` | 已删除 |
| prompt 草稿 | `PRECHECK_SKILL.md`、`PROMPT-agent-chat-history.md`、`PROMPT-model-config.md` 已移到 `docs/prompts/` |
| `docs/_drafts/` | 已清空并删除 |
| `docs/archive/` | 作为历史归档随仓库入库，不作为当前操作依据 |

保留：

- `scripts/demo-seed.sh` 仅用于演示主库，不用于 p0；
- `scripts/acceptance-*.sh` 仅作产品验收，不与 E1–E6 混用；
- `baseline-report.template.html` 只作为报告模板。

## 5. 暂缓的代码工作

在用户明确恢复实现前，以下均不再继续：

- `CHAT_QA_RECALL_ENABLED` / `CHAT_LLM_ENABLED` 的 Java 实现；
- p0 bootstrap / seed 初始化脚本；
- 新镜像部署与容器配置变更；
- Lucene / BM25 实现；
- 新检索、门禁、rerank 改动；
- 新迁移、新评测脚本、新实验指标实现。

当前脚本中虽已引用 QA/LLM 开关，但 Java 尚未实现，不能把它们当作已生效能力。

## 6. 文档定稿后的下一步

已完成：

1. 删除/归档清单已执行；
2. `docs/archive/` 已确定为历史归档并随仓库入库；
3. `问题清单.md` 已加入总体状态说明；
4. `问题清单.md` 的 15 条已逐项对照当前代码，全部标为 `open`，并注明当前 p0 是否触发。

恢复实现前仍需：

1. 确认未提交代码中哪些是必需功能，哪些只是历史遗留；
2. 确认当前 current 文档不再变化；
3. 再按“开关实现 → p0 初始化 → dev 实验 → heldout 验收 → Lucene”的顺序推进。

最终复现验收仍为：干净 clone + 新 Docker volume + `mvn test` + p0 初始化 + 数据审计 + `/api/search/verify` + E1–E6 dev。
