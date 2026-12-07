# 政策合规智能体 MVP（单体应用）

三资监管 · 资产处置、对外担保、资产租赁三场景闭环。**M1-M4 已交付**，M5 驾驶舱按场景分口径统计，预审意见单按场景隔离。

## 架构

单体 = 一个后端jar + 一个PostgreSQL实例（Docker两容器）。六业务模块进程内聚合：

| 模块 | 职责 | 状态 |
|------|------|------|
| policy-module | 政策/条款/义务/控制点管理、五级视图、义务人工修正 | ✅ |
| rule-module | 规则DSL管理 + 确定性评估（内置解释器，同数据同规则必同结论） | ✅ |
| audit-module | 三场景前置预审/申报单/风险事件/分口径统计 + 哈希链防篡改留痕 | ✅ |
| remediation-module | 整改工单状态机（复核通过联动风险事件闭环） | ✅ |
| agent-module | 政策拆解流水线（五步+人工门禁）/ AI归因 / 对话助手 | ✅ |
| llm-module | DeepSeek客户端（OpenAI兼容，脱敏/限流/留痕/降级） | ✅ |
| deploy/ocr | 内网 OCR 服务（RapidOCR / PP-OCR，扫描件异步识别） | ✅ |

技术栈：Java 21 · Spring Boot 3.3 · MyBatis-Plus · Flyway · PostgreSQL 16 + pgvector · Vue 3 · Vite · Element Plus · Pinia · Vue Router

> 当前检索层：默认 `SEARCH_MODE=hybrid`（结构/词面/语义 + RRF + rerank + EvidenceGate shadow）。
> 语义通道需要 TEI `embed`/`rerank` 容器与模型权重，未启动时自动降级为纯词面。
> 当前实施状态见 `docs/current/检索层-实施状态.md`；当前 E1–E6 评测矩阵见 `docs/current/检索层-评测矩阵.md`；待修复问题见 `docs/current/问题清单.md`；历史方案统一在 `docs/archive/`。

## 快速开始

```bash
# 1. PostgreSQL + 干净评测数据（新环境 / 同事复现）
docker compose up -d postgres
python3 scripts/db_restore.py --yes
docker compose up -d --build

# 2. 前端
cd web && npm install && npm run dev
# http://localhost:5173

# 3. 需要语义/精排时再下载模型并启动 TEI
python3 scripts/download_models.py
docker compose --profile search up -d embed rerank
# Apple Silicon 改用：
# docker compose -f docker-compose.yml -f docker-compose.macos.yml \
#   --profile search up -d embed rerank
```

> OCR 服务（`ocr`）随 `docker compose up -d --build` 一起构建启动，首次构建会把
> PP-OCR 模型打进镜像（约数分钟、镜像约 1GB）。本地验证：`curl http://127.0.0.1:8091/health`。
> 详见 `deploy/ocr/README.md`；不需要扫描件识别时设 `OCR_ENABLED=false`。

> 旧版 Word（`.doc`）与 RTF 由 `app` 镜像内置的 LibreOffice headless 转换，宿主机和开发机
> **无需安装 LibreOffice**。首次转换会初始化临时 profile，单文件约 1~5 秒；并发默认 1，
> 可用 `INGEST_DOC_CONVERT_CONCURRENCY` 调整。代价是 `app` 镜像会增大约 0.8~1GB
> （LibreOffice + 中文字体）。非 Docker 本地运行后端时，`.doc` 上传会提示未找到 `soffice`，
> 这是预期行为——请用 Docker 验证该路径。

> 只保留 PostgreSQL；历史 MySQL 迁移在 `db/archive/mysql/`，不参与运行。
> 干净数据快照是 `db/seed/clean-eval.dump`，只用于开发/演示，不导入生产。
> `scripts/demo-seed.sh` 是额外的演示剧本数据，不是评测库初始化的必需步骤。

前端 http://localhost:5173 ｜ API http://localhost:8080/api/stats/overview
评测入口：前端“评测中心 → 评测工作台”，由 Java 后端执行。

## 七屏功能（与界面原型一致）

1. **合规驾驶舱**——三资KPI、闭环运行状态、哈希链防篡改校验
2. **政策法规库**——上传政策、拆解状态跟踪
3. **政策拆解工作台**——五级视图（条款→义务→控制点→规则草稿），AI产出可人工修正，人工门禁审批发布
4. **前置预审**——申报单提交即时出具红/黄/通过意见单（命中规则+条款依据+建议）
5. **风险预警**——事件列表、AI归因分析、人工审批派单、证据链回放
6. **整改闭环**——泳道式工单流转，复核通过自动联动风险事件closed
7. **对话助手**——政策条款问答，答案溯源到原文条号

## 核心链路（10分钟演示剧本）

上传政策 → 五步拆解（DeepSeek/降级双路径）→ 人工门禁发布规则 → 带病申报即时红色预审 → 风险事件+AI归因 → 人工审批派单 → 工单六步闭环 → 事件自动closed → 哈希链全程留痕。

详见 `docs/操作手册与演示剧本.md`（含10分钟汇报讲解词、应急预案、验收清单）。

## 验收

```bash
sh scripts/acceptance-all.sh   # 全链路12项断言
sh scripts/acceptance-m1.sh    # M1专项（含篡改检测）
```

检索评测（清洗后 E1–E6，当前只跑 dev）：

```powershell
python scripts\audit_p0_eval_quality.py
powershell -ExecutionPolicy Bypass -File docs\eval\run_e1_e6.ps1 -Split dev -Repeat 3 -Warmup 3
```

评测资产统一在 `docs/eval/`；历史实验与旧跑分结果不参与当前矩阵。

## LLM策略（如实口径）

拆解/归因/问答支持DeepSeek与确定性降级双路径：配置`DEEPSEEK_API_KEY`走LLM（结构化JSON提示词），未配置或失败自动降级（界面标注模式）。**核心判定从不依赖LLM**——规则评估确定性可复现。

> 规则引擎说明：原方案DSL→DRL→Drools，因开发环境JDK23下Drools 7.74对Map事实谓词编译缺陷（getDialect NPE），M1起改为内置DSL解释器，语义等价；JDK21运行时如需RETE可换回，DSL不变。

## 目录结构

```
policy-compliance-mvp/
├── docker-compose.yml / Dockerfile   # app + postgres + ocr 容器
├── app/                # 启动模块（Flyway V1/V2迁移）
├── rule-module/ ... llm-module/      # 六业务模块
├── deploy/ocr/         # 内网 OCR 服务（RapidOCR + FastAPI）
├── web/                # Vue3 + Element Plus 七屏
├── scripts/            # demo-seed / acceptance / p0 数据质量工具
└── docs/
    ├── current/        # 当前实施状态、E1–E6 矩阵、参数与复现手册
    ├── eval/           # 当前 golden、评测脚本与耗时对比
    ├── prompts/        # 当前 prompt / precheck 说明
    └── archive/        # 历史方案，仅供追溯
```
