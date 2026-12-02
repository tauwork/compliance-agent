# P0 评测环境（pcm_p0）搭建记录

日期：2026-11-27
代码：`ead8ea8`（工作区干净）
用途：P0 问答链路（chunk 召回 + 权限/有效期过滤 + 打分拒答 + 句级引用）的专用检索层基线。

## 1. 环境拓扑

| 项 | 值 |
|---|---|
| 数据库 | `pcm_p0`（MySQL 容器 `pcm-mysql`，3306） |
| 后端容器 | `pcm-app-p0` |
| 后端地址 | `http://127.0.0.1:18082` |
| 镜像 | `complicance-agent-app:p0-local` |
| 镜像 ID | `sha256:48a45f20f7515141c9bfa66a0a5ab30ce6c2e65a43bd5f602fedf4a2f7273b58` |
| 评测账号 | `user_id=9001`，角色 `admin` |
| 检索开关 | `STRUCTURE_V2_ENABLED=true`，`CHAT_RETRIEVAL=auto` |
| 模型 | `DEEPSEEK_API_KEY` 为空，只跑 `demo-fallback` |
| 前端人工验收 | `5175 -> 18082`，配置 `web/vite.p0.config.js` |

旧环境保持不动：

```text
pcm         8080 / 5173
pcm_baseline 18081 / 5174
```

## 2. 数据库

从基线快照恢复：

```text
backups/pcm-rag-baseline-20261126.sql
```

导入后计数：

```text
policies=6
clauses=35
policy_chunks=61
policy_qa=41
flyway=V13
```

启动 `pcm-app-p0` 后 Flyway 自动迁移到 V16，V14/V15/V16 均成功。

## 3. 分片与条款关联

没有执行 `structure/rebuild`。

原因：dry-run 显示重建会改变条款集合和条号格式，会破坏 golden set 的 `clause_no` 口径：

| policy | 现有 clauses | rebuild 预览 clauses | 风险 |
|---|---:|---:|---|
| 1 | 5 | 10 | `第8条` 会变成 `第八条`，与 golden 不一致 |
| 2 | 4 | 4 | 无变化 |
| 3 | 5 | 5 | 无变化 |
| 4 | 3 | 1 | 会误判 3 条中的 2 条失效 |
| 5 | 18 | 17 | 会调整重复的「第五条」 |
| 6 | 0 | 17 | 测试文档，会引入重复内容 |

实际采用保守回填：

```powershell
python scripts\backfill_chunk_clause.py --db pcm_p0
python scripts\backfill_chunk_clause.py --db pcm_p0 --apply
```

结果：`links=35`，并做了两项隔离清理：

1. `policy id=6`（`三资合规管理制度_测试文档`）标记为 `archived`，不参与问答；
2. 无法关联条款的分片统一 `enabled=0`：
   - policy 1：6 个（章节头 + clause 表中不存在的第一条/第二条/第三条/第七条/第十六条）；
   - policy 5：1 个（文档标题片）；
   - policy 6：19 个（已归档）。

清理后：

```text
enabled=1 且 unit_type='clause' 的分片，clause_id 全部非空；
enabled_clause_without_clause_id = 0
```

### 4.1 数据一致性修复

P0 收尾时发现并修复了一处 chunk 与 clause 正文不一致：

```text
policy 2 / 第一条 / clause 40
clause      : 净资产的百分之五十
policy_chunk: 净资产的百分之六十
```

以 `policy.source_text`、`clause` 和 golden 备注为准，已将 `pcm_p0` 与 `pcm` 的 chunk 23 修正为 50%。  
修复后复核：`pcm_p0` 35 个 enabled clause chunk、`pcm` 319 个 enabled clause chunk，正文与父 clause 均无不一致。

## 4. 评测结果

命令：

```powershell
python docs\_drafts\eval\run_eval.py `
  --base http://127.0.0.1:18082 `
  --user-id 9001 `
  --out docs\_drafts\eval\run-p0-fallback-20261127.json
```

报告：

```text
docs/_drafts/eval/run-p0-fallback-20261127.json
docs/_drafts/eval/p0-report-20261127.html
```

可视化报告是单文件 HTML，双击即可打开，不依赖网络；重新生成：

```powershell
python docs\_drafts\eval\p0-setup\build_p0_report.py
```

provenance：

```text
git_commit=ead8ea8
git_dirty=false
golden_sha256=22cd9c7b61e69dc1
cases_run=60
user_id=9001
```

队 A（54 条计分）：

```text
recall_any             0.587
recall_all             0.543
top1_accuracy          0.261
zero_source_on_refuse  0.375
zero_source_on_recall  0.239
sources_returned_avg   2.69
duplicate_rate         0.0
cross_domain_leaks     3
```

`provenance.unverified_ids=[T01]` 属于队 B，不计入队 A 的 54 条分母；队 A 的 `n_unverified=0`。

答案层指标为 `null`：本次运行同时出现 `demo-fallback` 和 `no-hit`，answer 层不适用，属于预期。

### 4.2 P0 功能验收（2026-11-27）

在 `pcm_p0` 上补跑并通过：

| 项 | 结果 |
|---|---|
| `chen` 问资产处置 | `no-hit`，没有资产/担保/补充规定来源 |
| policy 1 临时置为过期 | policy 1 不再出现；恢复后正常 |
| policy 5 临时置为 draft | 仍可检索，符合 P0 口径 |
| 禁用 chunk 33 | 问答不再引用 chunk 33；恢复后正常 |
| 临时 table 分片 | 能作为 `unitType=table` 来源返回；测试后删除 |

测试用的临时过期、draft、禁用和表格分片都已恢复/清理。  
表格测试使用 `clause_id=NULL`，因为挂到已有 clause 时会被 clause 去重规则合并；表格挂父条款的展示仍需 P1 用真实表格数据复核。

## 5. 与旧基线的关系

不要用 `--compare` 直接对比：

```text
旧基线：pcm_baseline，V13，旧 ChatService 读 clause
P0：    pcm_p0，V16，chunk 召回 + 权限/有效期过滤
```

数据结构和检索源都变了，P0 这份 JSON 应作为后续 P1 的对比基线。

## 6. 启动 / 停止

后端：

```powershell
docker start pcm-app-p0
docker stop pcm-app-p0
docker logs -f pcm-app-p0
```

前端人工验收：

```powershell
cd web
npx vite --config vite.p0.config.js
# http://localhost:5175
```

访问请用 `localhost`：Vite 默认绑定 `localhost`（当前环境为 IPv6），用 `127.0.0.1:5175` 可能连不上；后端代理目标仍是 `127.0.0.1:18082`。

`web/vite.p0.config.js` 通过 `.git/info/exclude` 本地忽略，不进 git。

## 7. 当前状态

```text
pcm-app-p0: Up，18082
pcm_p0: V16，6 篇政策，enabled clause chunk 全部有 clause_id
P2 第一条 chunk/clause 已统一为 50%
权限/过期/draft/禁用/表格验收已补跑
git status --short: 空
未提交任何内容
```
