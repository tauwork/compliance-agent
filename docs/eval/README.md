# 当前检索评测目录

本目录只保留**当前可复现的评测资产**：golden、跑分器、统一 E1–E6 入口和耗时对比工具。历史实验、旧跑分结果、旧 HTML 报告和迁移期脚本已移出或删除。

> **评测主入口已迁到 Java 后端**：前端“评测工作台” → `/api/eval` →
> `EvalExecutionService` → `ChatService`。本目录的 `run_eval.py` /
> `run_e1_e6.ps1` 保留为历史 oracle / 对账工具，不是同事 onboarding 入口。
> 新环境请按 `docs/current/评测环境复现手册.md` 用标准 `pcm` 库启动。

## 文件

| 文件 | 作用 |
|---|---|
| `golden-set-v3.json` | 当前 95 题：60 道 dev 历史题 + 35 道 heldout 新题 |
| `run_eval.py` | 检索质量 + 逐题/逐次耗时评测 |
| `run_e1_e6.ps1` | 清洗后 E1–E6 统一执行入口 |
| `compare_latency.py` | 跨实验逐题耗时矩阵与回归统计 |
| `baseline-report.template.html` | 报告模板；不保存旧 HTML 结果 |

当前 golden sha：

```text
5519200d63f8213e
```

## 固定口径

- 数据库：干净评测库（本机历史名 `pcm_p0`；新环境恢复为标准 `pcm`）；
- `CHAT_QA_RECALL_ENABLED=false`；
- `CHAT_LLM_ENABLED=false`（检索评测）；
- `dev` 用于调参，`heldout` 只做阶段验收；
- 历史 `run-b-*` 与新 `run-v3-clean-*` 不可直接比较。

E1–E6 的精确定义见 `docs/current/检索层-评测矩阵.md`。

## 质量指标

- `recall_any`：至少命中一个必中组；
- `recall_all`：所有必中组命中；
- `top1_accuracy`：首条是合法依据；
- `zero_source_on_refuse`：应拒题零依据比例；
- `zero_source_on_recall`：应答题被误清空比例；
- `forbidden_source_hits`：精确禁入条款出现次数；
- `cross_domain_leaks`：禁入政策混入次数；
- `duplicate_rate`：重复依据占比，只记录不修饰。

`forbid_sources` 精确到政策+条款，用于识别“政策选对但相邻条款选错”。

## 耗时指标

每次 attempt 都记录客户端和服务端耗时：

```text
clientMs
chatTotalMs / historyMs / retrievalMs / contextMs
llmMs / persistenceMs / otherMs

retrieval:
  policyLoadMs / tokenizeMs
  structuredMs / lexicalMs / semanticMs
  fusionMs / chunkLoadMs / featureMs / rerankMs / gateMs
```

汇总：

- `client_attempted`：含失败/超时；
- `client_success`：仅成功；
- `server_chat_success`；
- `retrieval_success`；
- `by_mode / by_gate / by_rerank / by_category / by_turn`。

多轮按 turn 记录；E6 的 `gate_pass` 和 `gate_reject` 必须分开看。

## 执行

> **当前主入口**：启动标准 app 后，在 5173 的“评测工作台”直接启动 run；
> Java 后端执行并落库。下面的 PowerShell 命令仅用于历史 Python oracle 对账，
> 不是同事 onboarding 流程。

### 数据前置审计

```powershell
python scripts\audit_p0_eval_quality.py
```

必须全部 PASS。

### 纯检索评测

```powershell
powershell -ExecutionPolicy Bypass -File docs\eval\run_e1_e6.ps1 -Split dev -Repeat 3 -Warmup 3
```

只看 E5/E6：

```powershell
powershell -ExecutionPolicy Bypass -File docs\eval\run_e1_e6.ps1 -Only e5,e6 -Split dev -Repeat 3 -Warmup 3
```

脚本会在纯检索运行中检测到 `deepseek` 时失败，防止数据库默认 LLM 配置污染结果。QA/LLM 开关的 Java 实现需先补齐。

### 答案层评测

```powershell
powershell -ExecutionPolicy Bypass -File docs\eval\run_e1_e6.ps1 -Only e5,e6 -Split dev -WithLlm
```

### 只跑 heldout

```powershell
powershell -ExecutionPolicy Bypass -File docs\eval\run_e1_e6.ps1 -Split heldout -Repeat 1 -Warmup 3
```

### 逐题耗时矩阵

```powershell
python docs\eval\compare_latency.py `
  E1=docs\eval\run-v3-clean-e1-timing-dev.json `
  E2=docs\eval\run-v3-clean-e2-timing-dev.json `
  E3=docs\eval\run-v3-clean-e3-timing-dev.json `
  E4=docs\eval\run-v3-clean-e4-timing-dev.json `
  E5=docs\eval\run-v3-clean-e5-timing-dev.json `
  E6=docs\eval\run-v3-clean-e6-timing-dev.json `
  --baseline E5 --threshold-ms 100
```

## 报告口径约束

1. 只测量，不修饰；重复项只记录，不帮系统去重。
2. retrieval 只看 sources，answer 只在 deepseek/no-hit 口径适用时计算。
3. golden 或 corpus 变化后必须重建基线，不能与旧结果横比。
4. 未验证前置条件的用例记 `not_verified`，不当作通过，也不移出分母。
5. 样本小时的 p95 只用于定位长尾，不当作稳定容量结论。
6. 运行产物 `run-v3-clean-*.json/.log` 不入库；golden、脚本、README 入库。

## 版本控制

`docs/eval/` 已正式纳入版本控制；`docs/_drafts/` 继续作为忽略目录。历史 v2 golden 和清洗前快照已移到 `backups/`，不再作为默认可运行入口。
