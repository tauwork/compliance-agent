# 当前文档与清理清单（定稿）

> 定稿日期：2026-12-02
> 2026-12-09：第 1 节数字只描述当天的检索评测快照，不是租赁政策库。政策 16–20 的条款、分片、规则以 pcm 库和 `policy-module`、`agent-module`、`rule-module` 为准。`docs/资产租赁规则拆解与判定-设计稿.md` 与 `docs/资产租赁-结构解析与规则治理-设计稿-v0.2.md` 是提案，不是验收标准。
> 本文是 current 文档索引，也是工作区清理边界的唯一清单。
> 原则：**历史方案只归档，当前只保留一套代码、一份数据快照、一套 E1–E6 口径。**

## 1. 当前冻结事实

- 数据库：标准 `pcm`；快照来自本机历史评测库 `pcm_p0`，通过
  `db/seed/clean-eval.dump` + `scripts/db_restore.py` 恢复；
- 政策：6（5 个非归档 + 1 个 archived）；
- clause：39；chunk：60，其中 enabled 39；
- 有效 QA：20；隔离 QA：20；embedding：39；
- Golden：`docs/eval/golden-set-v3.json`，sha `5519200d63f8213e`；
- 当前矩阵：E1–E6 六个检索档位，与 LLM（含“无 LLM”）、QA 两个维度组成网格；首次基线仍按 `QA=false`、`LLM=false` 口径跑；
- 当前没有 BM25/BM25F/Lucene 实现，计划以新档位在 P3 接入，不前置；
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
| `评测自动化-实施状态.md` | 评测面实现状态、判分口径变更、已知债务 |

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
- `政策知识库逻辑讲解-*`；
- `评测报告-性能与可读性改造方案.md`（已实施，作为改造依据归档）。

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

## 5. 已恢复实现的代码工作

用户已于 2026-12-03 明确解除暂缓。原"暂缓清单"作废，改为下表状态跟踪。

| 工作项 | 状态 | 说明 |
|---|---|---|
| QA / LLM 开关 | **原方案撤销** | 不做 `CHAT_QA_RECALL_ENABLED` / `CHAT_LLM_ENABLED` 环境变量开关。QA 改为实验配置维度（`eval_experiment.qa_enabled`）；LLM 改为删除 `DeepSeekClient` 的环境变量兜底、只认界面配置。改完后脚本里的这两个变量不再被读取 |
| p0 bootstrap / seed | 未开始 | 依赖 `eval_*` 表与执行器就绪 |
| 新镜像部署与容器配置变更 | 进行中 | `docker-compose.yml` 已为 `app` 增加 `./docs/eval:/app/docs/eval:ro` 只读挂载（容器内原本读不到 golden）；镜像重建待执行器代码齐备后统一执行 |
| Lucene / BM25 | 未开始（P3） | 计划以新档位接入，不前置到 P0/P1 |
| 新检索、门禁、rerank 改动 | 进行中 | 检索参数注入层（`SearchParams` + 请求级覆盖，默认行为零漂移）。本期不改 `safe()` 吞异常与 rerank 静默回退，容错语义变更单独排期 |
| 新迁移、新评测脚本、新实验指标 | 已完成大部分 | V21/V22 迁移已落；判分 5 处修复与报告增强已完成；`run_e1_e6.ps1` 待按新表结构重写 |

评测面的实现状态、判分口径变更与已知债务，统一记录在 `评测自动化-实施状态.md`。

## 6. 下一步

已完成：

1. 删除/归档清单已执行；
2. `docs/archive/` 已确定为历史归档并随仓库入库；
3. `问题清单.md` 已加入总体状态说明；
4. `问题清单.md` 的 15 条已逐项对照当前代码，全部标为 `open`，并注明当前 p0 是否触发；
5. 暂缓令已解除，六项代码工作恢复实施（见 §5）。

推进顺序（2026-12-03 起）：

1. 检索参数注入层（`SearchParams` 请求级覆盖，默认行为零漂移）；
2. 删除 `DeepSeekClient` 的环境变量兜底，LLM 只认界面配置；
3. 评测执行器（run 生命周期 + 检索调用）与判分修复收口；
4. 首次 E1–E6 基线（dev、repeat=3、只跑一次，须在上述修复之后）；
5. 评测工作台页面（档位 / LLM / QA 配置、网格预览、报告展示、审计挂钩）；
6. Lucene / BM25（P3，以新档位接入）。

最终复现验收仍为：干净 clone + 新 Docker volume + `mvn test` + p0 初始化 + 数据审计 + `/api/search/verify` + E1–E6 dev。
