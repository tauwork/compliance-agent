<template>
  <div class="wrap">
    <div class="head">
      <div>
        <h2 class="pt">评测工作台</h2>
        <p class="pdesc">档位与 LLM 都是数据：配置实验 → 预览网格 → 一键执行 → 看可审计报告。未勾选档位/LLM 表示“全部”，不是“全选后写死”。</p>
      </div>
      <el-button :loading="loading" @click="loadInitial">刷新</el-button>
    </div>

    <el-alert v-if="pageError" :title="pageError" type="error" :closable="false" show-icon class="alert" />

    <el-tabs v-model="activeTab" class="tabs">
      <!-- ============================ 配置 ============================ -->
      <el-tab-pane label="配置与网格预览" name="config">
        <el-row :gutter="16">
          <el-col :xs="24" :lg="14">
            <el-card shadow="never" class="card">
              <template #header>
                <div class="card-head">
                  <span>实验配置</span>
                  <span v-if="dirty" class="dirty">有未保存修改</span>
                </div>
              </template>

              <el-form label-width="116px" size="small">
                <el-form-item label="实验">
                  <el-select v-model="selectedExpId" placeholder="新建实验" style="width:100%" @change="onSelectExperiment">
                    <el-option :value="null" label="＋ 新建实验" />
                    <el-option v-for="e in experiments" :key="e.id" :value="e.id"
                               :label="e.name + (e.isDefault ? '（默认）' : '')" />
                  </el-select>
                </el-form-item>
                <el-form-item label="实验名称" required>
                  <el-input v-model="form.name" maxlength="64" placeholder="如 首次 E1-E6 基线" />
                </el-form-item>

                <el-form-item label="档位">
                  <el-checkbox-group v-model="form.experimentCodes" class="choices">
                    <div v-for="t in tiers" :key="t.code || t.id" class="choice">
                      <el-checkbox :label="t.code" :disabled="!t.enabled">
                        <b>{{ t.code }}</b> · {{ t.name }}
                      </el-checkbox>
                      <el-tag v-if="t.builtin" size="small" effect="plain">内置</el-tag>
                      <el-tag v-if="!t.enabled" size="small" type="info" effect="plain">已停用</el-tag>
                    </div>
                  </el-checkbox-group>
                  <div v-if="!tiers.length" class="hint warn-text">没有读到任何档位：请检查 /api/eval/tiers 与服务状态。</div>
                  <div class="hint">不勾选 = 全部已启用档位（后端存 NULL 并动态解析，不会把 E1–E6 写死进实验）。已停用档位不可显式选中，否则保存会被后端拒绝。</div>
                </el-form-item>

                <el-form-item label="LLM 模型">
                  <div class="llm-row">
                    <el-select v-model="form.llmProviderIds" multiple collapse-tags collapse-tags-tooltip
                               placeholder="不选 = 只跑无 LLM 评测" style="flex:1">
                      <el-option v-for="p in llmOptions" :key="p.id" :value="p.id"
                                 :label="p.name + (p.enabled === false ? '（已停用）' : '')" />
                    </el-select>
                    <el-button size="small" :disabled="!llmOptions.length" @click="selectAllLlm">全选 LLM</el-button>
                  </div>
                  <div v-if="llmDenied" class="hint warn-text">模型列表接口 /system/models 仅管理员可读；上面用网格预览返回的 LLM 维度兜底。需要选新模型请联系管理员。</div>
                  <div class="hint">不选任何模型 = 只跑 E1-E6 的无 LLM 档；选择模型 = 跑对应档位的召回 + LLM 回答。停用的模型仍可选，网格预览会明确告警对应 trial 会失败。</div>
                  <el-checkbox v-model="form.includeNoLlm" class="no-llm"
                               :disabled="!form.llmProviderIds.length">包含「无 LLM」档</el-checkbox>
                  <div v-if="!form.llmProviderIds.length" class="hint warn-text">未选模型时固定包含无 LLM 档（否则网格为 0，后端会拒绝建单）。</div>
                </el-form-item>

                <el-form-item label="QA">
                  <el-radio-group v-model="form.qaEnabled">
                    <el-radio :label="false">关闭（单选）</el-radio>
                    <el-radio :label="true">开启（单选）</el-radio>
                  </el-radio-group>
                </el-form-item>

                <el-form-item label="split">
                  <el-select v-model="form.splitFilter" style="width:180px">
                    <el-option v-for="s in splitOptions" :key="s" :label="s" :value="s" />
                  </el-select>
                  <span class="hint inline">题数从 golden 集动态读取，不写死 60。</span>
                </el-form-item>

                <el-form-item label="repeat">
                  <el-input-number v-model="form.repeat" :min="1" :max="10" :step="1" />
                  <span class="hint inline">同题重跑验确定性，不是多次独立实验；LLM 档强制 1。</span>
                </el-form-item>
                <el-form-item label="warmup">
                  <el-input-number v-model="form.warmup" :min="0" :max="10" :step="1" />
                  <span class="hint inline">按 trial 级执行，每个 trial 各预热一次。</span>
                </el-form-item>
                <el-form-item label="设为默认">
                  <el-switch v-model="form.isDefault" />
                </el-form-item>

                <el-form-item>
                  <el-button type="primary" :loading="saving" @click="saveExperiment(false)">
                    {{ form.id ? '保存配置' : '新建实验' }}
                  </el-button>
                  <el-button v-if="form.id" :loading="saving" @click="saveExperiment(true)">另存为新实验</el-button>
                  <el-button v-if="form.id" type="danger" plain @click="removeExperiment">删除</el-button>
                  <el-button v-if="form.id" @click="refreshGrid(form.id)">刷新网格预览</el-button>
                </el-form-item>
              </el-form>
            </el-card>
          </el-col>

          <el-col :xs="24" :lg="10">
            <el-card shadow="never" class="card">
              <template #header>
                <div class="card-head">
                  <span>网格预览</span>
                  <el-tag v-if="grid && grid.degraded" type="warning" size="small">降级（题数不可计算）</el-tag>
                </div>
              </template>

              <div v-if="dirty" class="hint warn-text dirty-tip">
                当前表单已修改；下面仍是上次保存的配置对应的网格。点「保存配置」后会自动重算。
              </div>
              <div v-if="gridLoading" class="hint">正在重算网格…</div>
              <div v-if="gridError" class="hint warn-text">{{ gridError }}</div>

              <template v-if="grid">
                <div class="metrics">
                  <div class="m"><span class="m-k">trial 数</span><span class="m-v">{{ n(grid.trialCount) }}</span></div>
                  <div class="m"><span class="m-k">题数 / split</span>
                    <span class="m-v" :class="{ 'm-na': grid.caseCount === null || grid.caseCount === undefined }">
                      {{ grid.caseCount === null || grid.caseCount === undefined ? '无题可测 / 读不到' : n(grid.caseCount) }}
                    </span>
                  </div>
                  <div class="m"><span class="m-k">计划请求数</span>
                    <span class="m-v" :class="{ 'm-na': grid.plannedRequests === null || grid.plannedRequests === undefined }">
                      {{ grid.plannedRequests === null || grid.plannedRequests === undefined ? '无法计算' : n(grid.plannedRequests) }}
                    </span>
                  </div>
                  <div class="m"><span class="m-k">预估耗时</span>
                    <span class="m-v" :class="{ 'm-na': !grid.estimatedMinutes }">
                      {{ grid.estimatedMinutes ? n(grid.estimatedMinutes.min) + '–' + n(grid.estimatedMinutes.max) + ' 分钟' : '无法计算' }}
                    </span>
                  </div>
                </div>
                <div v-if="grid.estimatedMinutes && grid.estimatedMinutes.basis" class="basis">{{ grid.estimatedMinutes.basis }}</div>

                <div class="sec-title">展开的维度</div>
                <div class="axis"><span class="axis-k">档位</span>
                  <el-tag v-for="t in grid.tiers" :key="t.code" size="small" effect="plain" class="chip">
                    {{ t.code }}<span v-if="t.gateMode"> · gateMode={{ t.gateMode }}</span>
                  </el-tag>
                  <span v-if="!grid.tiers || !grid.tiers.length" class="m-na">（空）</span>
                </div>
                <div class="axis"><span class="axis-k">LLM</span>
                  <el-tag v-for="(l, i) in grid.llms" :key="i" size="small" effect="plain" class="chip"
                          :type="l.enabled === false ? 'warning' : 'info'">
                    {{ l.label }}<span v-if="l.enabled === false"> · 已停用</span>
                  </el-tag>
                  <span v-if="!grid.llms || !grid.llms.length" class="m-na">（空）</span>
                </div>

                <div v-if="gridWarnings.length" class="warn-block">
                  <div class="sec-title warn-text">关键提示（{{ gridWarnings.length }} 条 · 完整展示）</div>
                  <el-alert v-for="(w, i) in gridWarnings" :key="i" :title="w"
                            :type="String(w).indexOf('【') === 0 ? 'error' : 'warning'"
                            :closable="false" show-icon class="warn" />
                </div>
                <div v-else class="hint">无告警。</div>

                <div class="sec-title">golden 溯源</div>
                <div class="kv"><span>path</span><span class="mono">{{ golden.path || '-' }}</span></div>
                <div class="kv"><span>version</span><span class="mono">{{ golden.version || '-' }}</span></div>
                <div class="kv"><span>sha256</span><span class="mono ellipsis" :title="golden.sha256">{{ golden.sha256 || '-' }}</span></div>
                <div class="kv"><span>bySplit</span><span class="mono">{{ bySplitText }}</span></div>
                <div v-if="golden.error" class="hint warn-text">{{ golden.error }}</div>
              </template>
              <el-empty v-else description="选择或保存一个实验后显示网格" :image-size="64" />
            </el-card>
          </el-col>
        </el-row>
      </el-tab-pane>

      <!-- ============================ 执行 ============================ -->
      <el-tab-pane label="执行" name="run">
        <el-card shadow="never" class="card">
          <template #header>
            <div class="card-head">
              <span>一键执行</span>
              <el-button size="small" :loading="runsLoading" @click="loadRuns">刷新运行列表</el-button>
            </div>
          </template>
          <div class="run-bar">
            <el-select v-model="runExpId" placeholder="选择要执行的实验" style="width:360px">
              <el-option v-for="e in experiments" :key="e.id" :value="e.id" :label="e.name" />
            </el-select>
            <el-button type="primary" :loading="starting" @click="startRun(runExpId)">开始评测</el-button>
            <span class="hint">异步执行：接口返回 runId 后前端轮询到终态（completed / failed / cancelled）。</span>
          </div>
          <div v-if="runsError" class="hint warn-text">{{ runsError }}</div>

          <el-table :data="runs" size="small" border style="width:100%" class="table" row-key="runKey">
            <el-table-column prop="id" label="Run" width="80">
              <template #default="{ row }">#{{ n(runIdOf(row)) }}</template>
            </el-table-column>
            <el-table-column label="实验" min-width="160">
              <template #default="{ row }">{{ expNameOf(row) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="150">
              <template #default="{ row }">
                <el-tag :type="statusType(row.status)" size="small">{{ statusText(row.status) }}</el-tag>
                <el-tag v-if="isVoided(row)" size="small" type="danger" effect="plain" class="chip">已作废</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="Trial 进度" width="180">
              <template #default="{ row }">
                <el-progress :percentage="pct(trialDone(row), trialPlanned(row))"
                             :status="row.status === 'failed' ? 'exception' : (row.status === 'completed' ? 'success' : '')" />
                <div class="tiny">{{ n(trialDone(row)) }} / {{ n(trialPlanned(row)) }}</div>
              </template>
            </el-table-column>
            <el-table-column label="题目进度" width="180">
              <template #default="{ row }">
                <el-progress :percentage="pct(caseDone(row), casePlanned(row))" color="#5278a8" />
                <div class="tiny">{{ n(caseDone(row)) }} / {{ n(casePlanned(row)) }}</div>
              </template>
            </el-table-column>
            <el-table-column label="开始时间" width="170">
              <template #default="{ row }">{{ pick(row, 'createdAt', 'created_at', 'startedAt') || '-' }}</template>
            </el-table-column>
            <el-table-column label="操作" width="220" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" :disabled="!isTerminal(row.status)" @click="openReport(runIdOf(row))">查看报告</el-button>
                <el-button link @click="pollOnce(runIdOf(row))">刷新</el-button>
                <el-button v-if="!isTerminal(row.status)" link type="danger" @click="cancelRun(row)">取消</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div v-if="!runs.length && !runsLoading" class="hint">还没有 run。选一条实验点「开始评测」。</div>
        </el-card>
      </el-tab-pane>

      <!-- ============================ 报告 ============================ -->
      <el-tab-pane label="报告" name="report">
        <el-card shadow="never" class="card">
          <template #header>
            <div class="card-head">
              <span>运行报告</span>
              <div class="run-bar tight">
                <el-select v-model="selectedRunId" placeholder="选择 run" style="width:280px">
                  <el-option v-for="r in reportRunOptions" :key="runIdOf(r)" :value="runIdOf(r)"
                             :label="'#' + runIdOf(r) + ' · ' + expNameOf(r) + ' · ' + statusText(r.status) + (isVoided(r) ? ' · 已作废' : '')" />
                </el-select>
                <el-checkbox v-model="showVoidedRuns">显示已作废 run</el-checkbox>
                <el-button type="primary" :loading="reportLoading" :disabled="!selectedRunId" @click="loadReport(selectedRunId)">加载报告</el-button>
              </div>
            </div>
          </template>

          <div v-if="reportError" class="hint warn-text">{{ reportError }}</div>
          <div v-if="reportLoading" class="hint">正在读取报告…</div>

          <template v-if="report">
            <div class="sec-title h">Run 摘要</div>
            <div class="sum-card" :class="{ voided: reportVoided }">
              <div class="sum-head">
                <span class="sum-title">#{{ n(runMeta.runId) }} · {{ runMeta.experimentName || '—' }}</span>
                <el-tag size="small" :type="statusType(runMeta.status)">{{ statusText(runMeta.status) }}</el-tag>
                <el-tag v-if="reportVoided" size="small" type="danger" effect="dark">已作废</el-tag>
                <span v-if="reportVoided && runMeta.voidReason" class="hint warn-text">作废原因：{{ runMeta.voidReason }}</span>
              </div>
              <el-descriptions :column="4" size="small" border class="prov">
                <el-descriptions-item label="开始时间">{{ n(runMeta.createdAt) }}</el-descriptions-item>
                <el-descriptions-item label="结束时间">{{ n(runMeta.finishedAt) }}</el-descriptions-item>
                <el-descriptions-item label="总墙钟">{{ formatDuration(runMeta.wallMs) }}</el-descriptions-item>
                <el-descriptions-item label="吞吐">
                  {{ perfOverview.throughput === null ? '—' : perfOverview.throughput.toFixed(2) + ' 题/分钟' }}
                </el-descriptions-item>
                <el-descriptions-item label="trial 进度">
                  {{ n(runMeta.trialCount) }} / {{ n(runMeta.plannedTrialCount) }}
                </el-descriptions-item>
                <el-descriptions-item label="题目进度">
                  {{ n(runMeta.executedCaseCount) }} / {{ n(runMeta.plannedCaseCount) }}
                  <span v-if="runMeta.skippedCaseCount" class="hint">（跳过 {{ runMeta.skippedCaseCount }}）</span>
                </el-descriptions-item>
                <el-descriptions-item label="repeat / warmup">
                  {{ n(runMeta.repeat) }} / {{ n(runMeta.warmup) }}
                </el-descriptions-item>
                <el-descriptions-item label="计划请求数">{{ n(runMeta.plannedRequests) }}</el-descriptions-item>
                <el-descriptions-item label="golden 版本">{{ n(runMeta.goldenVersion) }}</el-descriptions-item>
                <el-descriptions-item label="预估耗时">
                  {{ reportGrid && reportGrid.estimatedMinutes ? reportGrid.estimatedMinutes.min + '–' + reportGrid.estimatedMinutes.max + ' 分钟' : '无法计算' }}
                </el-descriptions-item>
                <el-descriptions-item label="实际耗时">
                  {{ runMeta.wallMs === null || runMeta.wallMs === undefined ? '—' : (runMeta.wallMs / 60000).toFixed(1) + ' 分钟' }}
                </el-descriptions-item>
                <el-descriptions-item label="耗时口径">
                  预估不含 rerank 波动与门禁提前返回
                </el-descriptions-item>
                <el-descriptions-item label="数据快照" :span="4">
                  <template v-if="dataSnapshot">
                    policy {{ n(dataSnapshot.policies) }} / enabled {{ n(dataSnapshot.activePolicies) }}
                    · clause {{ n(dataSnapshot.clauses) }}
                    · chunk {{ n(dataSnapshot.chunks) }} / enabled {{ n(dataSnapshot.enabledChunks) }}
                    · embedding {{ n(dataSnapshot.embeddings) }}
                    · QA {{ n(dataSnapshot.qa) }}
                  </template>
                  <span v-else class="m-missing">字段未提供（旧版报告）</span>
                </el-descriptions-item>
              </el-descriptions>
            </div>

            <div class="sec-title h">结论 <span class="hint">（自动生成，需人工复核）</span></div>
            <div class="metrics core">
              <div v-for="c in conclusions" :key="c.label" class="m">
                <span class="m-k">{{ c.label }}</span>
                <span class="m-v">{{ c.value }}</span>
              </div>
            </div>
            <el-collapse class="glossary">
              <el-collapse-item title="指标释义（中文口径）">
                <div v-for="g in glossary" :key="g.k" class="kv">
                  <span class="mono glossary-k">{{ g.k }}</span>
                  <span>{{ g.d }}</span>
                </div>
              </el-collapse-item>
            </el-collapse>

            <div class="sec-title h">核心召回指标</div>
            <div class="legend">
              <span class="legend-item"><i class="swatch na"></i>无题可测 = null（分母为 0）</span>
              <span class="legend-item"><i class="swatch zero"></i>测了未命中 = 0</span>
            </div>
            <div class="metrics core">
              <div v-for="m in coreMetrics" :key="m.key" class="m">
                <span class="m-k" :title="m.desc">{{ m.label }}</span>
                <span class="m-v" :class="metricClass(metric(m.key))" :title="metricTitle(metric(m.key))">{{ metricText(metric(m.key)) }}</span>
              </div>
            </div>

            <div class="sec-title h">性能</div>
            <el-table :data="perfRows" size="small" border class="table">
              <el-table-column label="档位 / LLM" min-width="150" fixed>
                <template #default="{ row }">{{ row.tier }} / {{ llmText(row.llm) }}</template>
              </el-table-column>
              <el-table-column label="题数（单轮/多轮）" width="140">
                <template #default="{ row }">{{ row.nCases }}（{{ row.nSingle }} / {{ row.nMulti }}）</template>
              </el-table-column>
              <el-table-column label="一次问答" width="110">
                <template #default="{ row }">{{ formatLatency(row.clientMean) }}</template>
              </el-table-column>
              <el-table-column width="180">
                <template #header><span title="含全部 repeat 与 turn 的整题耗时">跑完一道题（单轮/多轮）</span></template>
                <template #default="{ row }">{{ formatLatency(row.singleCaseMean) }} / {{ formatLatency(row.multiCaseMean) }}</template>
              </el-table-column>
              <el-table-column label="本档用时" width="110">
                <template #default="{ row }">{{ formatTrialTime(row.trialMs) }}</template>
              </el-table-column>
              <el-table-column label="主要耗时" width="120">
                <template #default="{ row }">{{ majorCostText(row) }}</template>
              </el-table-column>
              <el-table-column label="hit@5（单轮/多轮）" min-width="190">
                <template #default="{ row }">
                  <span :class="metricClass(row.hitAt5)">{{ hitPairText(row) }}</span>
                </template>
              </el-table-column>
              <el-table-column v-if="hasLlmColumn" label="LLM 用时" width="110">
                <template #default="{ row }">{{ isNoLlm(row.llm) ? '未启用' : formatLatency(row.llmMean) }}</template>
              </el-table-column>
              <el-table-column label="异常（error / timeout）" width="160">
                <template #default="{ row }">{{ n(row.nError) }} / {{ n(row.nTimeout) }}</template>
              </el-table-column>
            </el-table>
            <div class="hint">
              “一次问答” = 单次 attempt 的平均耗时；“跑完一道题” = <span class="mono">sum(attempts[].clientMs)</span> 的整题均值，
              <b>含 {{ repeatCount === null ? '—' : repeatCount }} 次重复</b>（多轮题另含多轮问答）。
              主要耗时按本 run 每个档位的实际数据实时计算，不写死档位。
              <span v-if="!reportTrials.length" class="warn-text">本报告未返回 <span class="mono">trials[].durationMs</span>，“本档用时”显示为“—”；重建/重启 p0 镜像后即可恢复。</span>
            </div>

            <div class="sec-title h">多轮问答</div>
            <div class="hint">多轮题单独成块，不混入单轮平均；题数按 <span class="mono">cases[].cat === 'followup'</span> 判定。</div>
            <el-table :data="multiTurnRows" size="small" border class="table">
              <el-table-column label="档位 / LLM" min-width="150" fixed>
                <template #default="{ row }">{{ row.tier }} / {{ llmText(row.llm) }}</template>
              </el-table-column>
              <el-table-column label="多轮题数 / 占比" width="150">
                <template #default="{ row }">{{ row.nMulti }} / {{ row.nCases }}（{{ percentText(row.nCases ? row.nMulti / row.nCases : null) }}）</template>
              </el-table-column>
              <el-table-column label="平均轮数" width="100">
                <template #default="{ row }">{{ formatTurns(row.avgTurns) }}</template>
              </el-table-column>
              <el-table-column label="首轮平均" width="110">
                <template #default="{ row }">{{ formatLatency(row.firstTurnMean) }}</template>
              </el-table-column>
              <el-table-column label="追问轮平均" width="120">
                <template #default="{ row }">{{ formatLatency(row.followTurnMean) }}</template>
              </el-table-column>
              <el-table-column label="多轮题跑完一道" width="140">
                <template #default="{ row }">{{ formatLatency(row.multiCaseMean) }}</template>
              </el-table-column>
              <el-table-column label="单轮题跑完一道" width="140">
                <template #default="{ row }">{{ formatLatency(row.singleCaseMean) }}</template>
              </el-table-column>
              <el-table-column label="多轮 hit@5" width="110">
                <template #default="{ row }"><span :class="metricClass(row.multiHitAt5)">{{ percentText(row.multiHitAt5) }}</span></template>
              </el-table-column>
              <el-table-column label="单轮 hit@5" width="110">
                <template #default="{ row }"><span :class="metricClass(row.singleHitAt5)">{{ percentText(row.singleHitAt5) }}</span></template>
              </el-table-column>
            </el-table>
            <el-alert v-if="multiTurnRow" :title="multiTurnConclusion" type="info" :closable="false" show-icon class="warn" />
            <div v-else class="hint">本 run 没有多轮题（cat=followup）。</div>
            <template v-if="multiTurnRow">
              <div class="run-bar tight" style="margin-top:10px">
                <span class="hint">逐题表：</span>
                <el-select v-model="multiTurnTier" style="width:190px">
                  <el-option v-for="r in multiTurnRows" :key="r.key" :label="r.tier + ' / ' + llmText(r.llm)" :value="r.key" />
                </el-select>
                <span class="hint">首轮 → 追问轮按 attempts[].turn 还原；null 显示“无题可测”。</span>
              </div>
              <el-table :data="multiTurnCaseRows" size="small" border class="table">
                <el-table-column prop="caseId" label="题号" width="100" />
                <el-table-column label="第一轮 → 第二轮" min-width="320">
                  <template #default="{ row }">{{ row.qa }}</template>
                </el-table-column>
                <el-table-column label="hit@5" width="110">
                  <template #default="{ row }">
                    <span :class="metricClass(row.hitAt5)">{{ row.hitAt5 === null ? '无题可测' : (row.hitAt5 ? '✅' : '❌') }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="跑完一道题" width="130">
                  <template #default="{ row }">{{ formatLatency(row.totalMs) }}</template>
                </el-table-column>
              </el-table>
            </template>

            <el-collapse class="glossary" style="margin-top:16px">
              <el-collapse-item title="耗时诊断（技术指标，不占主表）">
                <div class="hint">点开某一档查看耗时瀑布与阶段均值。retrieval 是 chatTotal 的子集，rerank/gate 又是 retrieval 的子集，不能相加。</div>
                <el-collapse>
                  <el-collapse-item v-for="r in perfRows" :key="r.key" :title="r.tier + ' / ' + llmText(r.llm) + ' · ' + r.nCases + ' 题'">
                    <div class="sec-title">一次问答耗时瀑布</div>
                    <pre class="pre waterfall">{{ waterfallText(r) }}</pre>
                    <el-table :data="diagStageRows(r)" size="small" border class="table">
                      <el-table-column prop="label" label="阶段" min-width="170" />
                      <el-table-column prop="field" label="技术字段" width="150">
                        <template #default="{ row }"><span class="mono">{{ row.field }}</span></template>
                      </el-table-column>
                      <el-table-column label="均值" width="110">
                        <template #default="{ row }">{{ formatLatency(row.value) }}</template>
                      </el-table-column>
                      <el-table-column label="占一次问答" width="120">
                        <template #default="{ row }">{{ shareText(row.value, r.clientMean) }}</template>
                      </el-table-column>
                    </el-table>
                    <div class="hint">逐 attempt 明细（run / turn / status / clientMs / mode / retrievalMode / gateReason / retrievalMs / rerankMs / gateMs / llmMs / persistenceMs / error）见下方「逐题明细」展开行。</div>
                  </el-collapse-item>
                </el-collapse>

                <div class="sec-title">运行总览（整 run）</div>
                <div class="metrics core">
                  <div class="m"><span class="m-k">总墙钟</span><span class="m-v">{{ formatDuration(perfOverview.wallMs) }}</span></div>
                  <div class="m"><span class="m-k">正式题耗时（sum attempts.clientMs）</span><span class="m-v">{{ formatDuration(perfOverview.formalMs) }}</span></div>
                  <div class="m"><span class="m-k">warmup + 间隙</span><span class="m-v">{{ formatDuration(perfOverview.overheadMs) }}</span></div>
                  <div class="m"><span class="m-k">单题总耗时 均值 / p50 / p95 / max</span>
                    <span class="m-v">{{ formatMs(perfOverview.caseMean) }} / {{ formatMs(perfOverview.caseP50) }} / {{ formatMs(perfOverview.caseP95) }} / {{ formatMs(perfOverview.caseMax) }}</span>
                  </div>
                  <div class="m"><span class="m-k">attempts / error / timeout</span>
                    <span class="m-v">{{ n(perfOverview.nAttempts) }} / {{ n(perfOverview.nError) }} / {{ n(perfOverview.nTimeout) }}</span>
                  </div>
                  <div class="m"><span class="m-k">吞吐</span>
                    <span class="m-v">{{ perfOverview.throughput === null ? '—' : perfOverview.throughput.toFixed(2) + ' 题/分钟' }}</span>
                  </div>
                </div>
                <div class="hint">
                  单题总耗时 = 该题全部 repeat × turn 的 <span class="mono">attempts[].clientMs</span> 之和；
                  <span class="mono">client_ms</span> 只是最后一个成功 attempt 的快照，不是平均值。
                  p95 在 n&lt;20 时样本不足，仅供参考。
                  <span v-if="p95SampleSmall" class="warn-text">本 run 单题样本 n={{ reportCases.length }}（&lt;20），p95 仅供参考。</span>
                </div>
              </el-collapse-item>
            </el-collapse>

            <div class="sec-title h">LLM 回答总论</div>
            <template v-if="llmSummary.n_cases === 0">
              <el-alert title="本次 run 没有 LLM 档（只跑了无 LLM 评测），因此没有 LLM 回答可统计。"
                        type="info" :closable="false" show-icon class="warn" />
            </template>
            <template v-else-if="llmSummaryProvided">
              <div class="hint">LLM 档样本数 n_cases = {{ n(llmSummary.n_cases) }}</div>
              <div class="metrics core">
                <div class="m">
                  <span class="m-k">answer.applicable</span>
                  <span :class="metricClass(llmAnswer.applicable)" :title="metricTitle(llmAnswer.applicable)">{{ metricText(llmAnswer.applicable) }}</span>
                </div>
                <div v-for="m in llmAnswerMetrics" :key="m.key" class="m">
                  <span class="m-k" :title="m.desc">{{ m.label }}</span>
                  <span class="m-v" :class="metricClass(answerMetric(m.key))" :title="metricTitle(answerMetric(m.key))">{{ metricText(answerMetric(m.key)) }}</span>
                </div>
              </div>
              <div class="hint" v-if="llmAnswer.reason !== undefined">口径说明：{{ metricText(llmAnswer.reason) }}</div>
              <div class="sec-title">LLM 答案层细表</div>
              <el-descriptions :column="3" size="small" border class="prov">
                <el-descriptions-item label="applicable">{{ displayValue(llmDetail.applicable) }}</el-descriptions-item>
                <el-descriptions-item label="refusal_accuracy">{{ displayValue(llmDetail.refusal_accuracy) }}</el-descriptions-item>
                <el-descriptions-item label="citation_precision">{{ displayValue(llmDetail.citation_precision) }}</el-descriptions-item>
                <el-descriptions-item label="field_accuracy">{{ displayValue(llmDetail.field_accuracy) }}</el-descriptions-item>
                <el-descriptions-item label="over_refusal_rate">{{ displayValue(llmDetail.over_refusal_rate) }}</el-descriptions-item>
                <el-descriptions-item label="refuse_no_marker">{{ displayValue(llmDetail.refuse_no_marker) }}</el-descriptions-item>
                <el-descriptions-item label="平均答案字数">
                  {{ llmDetail.avgAnswerChars === null ? '—' : Math.round(llmDetail.avgAnswerChars) }}
                </el-descriptions-item>
                <el-descriptions-item label="LLM 档题数">{{ reportCases.filter(c => isLlmCase(c)).length }}</el-descriptions-item>
                <el-descriptions-item label="无 LLM 时">明确 applicable=false，不显示 0</el-descriptions-item>
              </el-descriptions>
            </template>
            <div v-else class="hint">报告未提供 llm_answer_summary 字段（旧版报告或后端仍在并行改造），本区块降级为空；不影响其它指标。</div>

            <div class="sec-title h">按档位 × LLM 召回对比</div>
            <el-table :data="cellRows" size="small" border class="table">
              <el-table-column label="档位 / LLM" prop="cell" min-width="170" fixed />
              <el-table-column label="n" width="64">
                <template #default="{ row }">{{ n(row.n_cases) }}</template>
              </el-table-column>
              <el-table-column v-for="c in tierColumns" :key="c.key" :label="c.label" :min-width="c.width">
                <template #default="{ row }">
                  <span :class="metricClass(metricOf(row, c.key))" :title="metricTitle(metricOf(row, c.key))">
                    {{ metricText(metricOf(row, c.key)) }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
            <div class="hint">每行是一个档位 × LLM 组合（如 E1 / none）。优先读报告的 by_cell；缺失时由逐题明细按 experimentLabel + llmLabel 实时聚合，null 不进分母。</div>

            <div class="sec-title h">详细召回指标 · 按档位对比</div>
            <el-table :data="tierRows" size="small" border class="table">
              <el-table-column prop="tier" label="档位" min-width="110" fixed />
              <el-table-column prop="n_cases" label="n" width="64">
                <template #default="{ row }">{{ n(row.n_cases) }}</template>
              </el-table-column>
              <el-table-column v-for="c in tierColumns" :key="c.key" :label="c.label" :min-width="c.width">
                <template #default="{ row }">
                  <span :class="metricClass(metricOf(row, c.key))" :title="metricTitle(metricOf(row, c.key))">
                    {{ metricText(metricOf(row, c.key)) }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
            <div class="hint">表格按档位分组，便于看出哪一档好。数值来自报告的 byTier 分组；若报告未带分组，则由逐题明细按档位实时聚合，口径与聚合层一致（null 不进分母）。</div>

            <div class="sec-title h">按问法拆解</div>
            <el-table :data="variantRows" size="small" border class="table">
              <el-table-column prop="key" label="档位 / 问法" min-width="170" fixed />
              <el-table-column label="n" width="64"><template #default="{ row }">{{ n(row.n) }}</template></el-table-column>
              <el-table-column label="recall_any" width="110">
                <template #default="{ row }"><span :class="metricClass(row.recall_any)">{{ metricText(row.recall_any) }}</span></template>
              </el-table-column>
              <el-table-column label="top1" width="100">
                <template #default="{ row }"><span :class="metricClass(row.top1)">{{ metricText(row.top1) }}</span></template>
              </el-table-column>
              <el-table-column label="hit@5" width="100">
                <template #default="{ row }"><span :class="metricClass(row.hit_at_5)">{{ metricText(row.hit_at_5) }}</span></template>
              </el-table-column>
            </el-table>
            <div class="hint">按 verdict.variant 分组（verbatim / synonym / colloquial）。n&lt;20 的分组标注为样本不足，不据此下结论。</div>

            <div class="sec-title h">代表题横向矩阵</div>
            <el-table :data="repMatrix.rows" size="small" border class="table">
              <el-table-column prop="caseId" label="case_id" width="120" fixed />
              <el-table-column label="题" min-width="220">
                <template #default="{ row }"><span class="ellipsis" :title="row.question">{{ row.question }}</span></template>
              </el-table-column>
              <el-table-column v-for="t in repMatrix.tiers" :key="t" :label="t" width="150">
                <template #default="{ row }">
                  <template v-if="row.cells[t]">
                    <div>top1={{ metricText(pick(row.cells[t], 'top1Hit', 'top1_hit')) }} · hit@5={{ metricText(pick(row.cells[t], 'hitAt5', 'hit_at_5')) }}</div>
                    <div class="tiny">{{ formatMs(caseTotalClientMs(row.cells[t])) }} · rerank {{ formatMs(caseRerankMs(row.cells[t])) }}</div>
                  </template>
                  <span v-else class="m-na">—</span>
                </template>
              </el-table-column>
            </el-table>
            <div class="hint">默认选“档位间命中差异最大”的 6–8 题；同题跨档位对比，看哪一档在具体题上掉分、慢在哪。</div>

            <div class="sec-title h">门禁误伤 / 漏拒名单</div>
            <div v-if="gateList.length" class="table">
              <el-table :data="gateList" size="small" border class="table">
                <el-table-column prop="caseId" label="case_id" width="120" />
                <el-table-column prop="tier" label="档位" width="90" />
                <el-table-column prop="kind" label="类型" width="180" />
                <el-table-column label="题" min-width="220">
                  <template #default="{ row }"><span class="ellipsis" :title="row.question">{{ row.question }}</span></template>
                </el-table-column>
                <el-table-column prop="reason" label="gateReason / 说明" min-width="180" />
              </el-table>
            </div>
            <div v-else class="hint">本 run 没有门禁拒绝、E5→E6 清空或“该拒但有来源”的题。</div>

            <div class="sec-title h">配置快照</div>
            <template v-if="configTrials.length">
              <el-collapse>
                <el-collapse-item v-for="t in configTrials" :key="t.key" :title="t.label + ' · ' + (t.effectivePath || 'path 未提供')">
                  <div class="hint">effectivePath = {{ displayValue(t.effectivePath) }}；inactiveOverrides = {{ t.inactiveOverrides.length ? t.inactiveOverrides.join(', ') : '无' }}</div>
                  <div class="cfg-grid">
                    <div v-for="k in t.keys" :key="k.key" class="kv cfg-kv" :class="{ diff: k.diff }">
                      <span class="mono">{{ k.key }}</span>
                      <span class="mono">{{ displayValue(k.value) }}</span>
                    </div>
                  </div>
                </el-collapse-item>
              </el-collapse>
              <div class="hint">每个 trial 展示 18 键全量；与第一个 trial 不同的键用橙色标出。数据来源：report.config_snapshot.trials[].overrides。</div>
            </template>
            <div v-else class="hint">报告未提供 config_snapshot（旧版报告），本区块降级为空。</div>

            <div class="sec-title h">零覆盖区（null ≠ 0）</div>
            <el-alert title="以下是“没有题可测”的指标（null），不是“测了没命中”（0）。不要把这里的指标读成 0 或 '-'。"
                      type="warning" :closable="false" show-icon class="warn" />
            <div v-if="zeroMetrics.length" class="zero-list">
              <el-tag v-for="z in zeroMetrics" :key="z" type="info" effect="plain" class="chip">
                {{ z }} · 无题可测
              </el-tag>
            </div>
            <div v-else class="hint">本 run 所有受监控指标均有题可测（zero_coverage_metrics 为空）。</div>

            <div class="sec-title h">逐题明细</div>
            <div class="run-bar tight">
              <el-checkbox v-model="onlyLlm">只看 LLM 档（llm_label ≠ none）</el-checkbox>
              <el-select v-model="llmFilter" placeholder="全部 LLM" clearable style="width:160px">
                <el-option v-for="l in llmLabelOptions" :key="l" :label="l" :value="l" />
              </el-select>
              <el-select v-model="tierFilter" placeholder="全部档位" clearable style="width:130px">
                <el-option v-for="t in tierFilterOptions" :key="t" :label="t" :value="t" />
              </el-select>
              <el-select v-model="variantFilter" placeholder="全部问法" clearable style="width:150px">
                <el-option v-for="v in variantFilterOptions" :key="v" :label="v" :value="v" />
              </el-select>
              <el-select v-model="resultFilter" placeholder="全部结果" clearable style="width:150px">
                <el-option label="命中" value="hit" />
                <el-option label="未命中" value="miss" />
                <el-option label="无题可测" value="na" />
                <el-option label="error" value="error" />
              </el-select>
              <el-checkbox v-model="sortSlowest">按题总耗时降序</el-checkbox>
              <span class="hint">共 {{ visibleCases.length }} 条 · 点行展开看详细召回指标、耗时与 attempts</span>
            </div>
            <el-table :data="visibleCases" size="small" border class="table" row-key="_key">
              <el-table-column type="expand">
                <template #default="{ row }">
                  <div class="case-expand">
                    <div class="sec-title">题目</div>
                    <div class="pre">{{ caseQuestion(row) }}</div>
                    <div class="sec-title">命中判定（recall_any）</div>
                    <div :class="metricClass(caseHit(row))">{{ caseHitText(row) }}</div>
                    <div class="sec-title">详细召回指标</div>
                    <div class="detail-metrics">
                      <span v-for="m in caseMetricDefs" :key="m.key" class="detail-m">
                        <span class="dk">{{ m.label }}</span>
                        <span :class="metricClass(caseMetric(row, m.key))" :title="metricTitle(caseMetric(row, m.key))">{{ metricText(caseMetric(row, m.key)) }}</span>
                      </span>
                    </div>
                    <div class="sec-title">耗时（主 attempt + 全部 attempts）</div>
                    <div class="detail-metrics">
                      <span class="detail-m"><span class="dk">clientMs（主 attempt）</span><span>{{ formatMs(caseClientMs(row)) }}</span></span>
                      <span class="detail-m"><span class="dk">attempts</span><span>{{ n(caseAttempts(row).length) }}</span></span>
                      <span class="detail-m"><span class="dk">totalClientMs</span><span>{{ formatMs(caseTotalClientMs(row)) }}</span></span>
                      <span class="detail-m"><span class="dk">repeat p50</span><span>{{ formatMs(caseRepeatClient(row, 'p50')) }}</span></span>
                      <span class="detail-m"><span class="dk">repeat p95</span><span>{{ formatMs(caseRepeatClient(row, 'p95')) }}</span></span>
                      <span class="detail-m"><span class="dk">retrievalMs</span><span>{{ formatMs(caseRetrievalMs(row)) }}</span></span>
                      <span class="detail-m"><span class="dk">rerankMs</span><span>{{ formatMs(caseRerankMs(row)) }}</span></span>
                      <span class="detail-m"><span class="dk">gateMs</span><span>{{ formatMs(caseGateMs(row)) }}</span></span>
                      <span class="detail-m"><span class="dk">llmMs</span><span>{{ formatMs(caseLlmMs(row)) }}</span></span>
                      <span class="detail-m"><span class="dk">persistenceMs</span><span>{{ formatMs(casePersistenceMs(row)) }}</span></span>
                    </div>
                    <el-table v-if="caseAttempts(row).length" :data="caseAttempts(row)" size="small" border class="table">
                      <el-table-column label="run" width="56"><template #default="{ row: a }">{{ n(pick(a, 'run')) }}</template></el-table-column>
                      <el-table-column label="turn" width="60"><template #default="{ row: a }">{{ n(pick(a, 'turn')) }}</template></el-table-column>
                      <el-table-column label="status" width="86"><template #default="{ row: a }">{{ n(pick(a, 'status')) }}</template></el-table-column>
                      <el-table-column label="clientMs" width="90"><template #default="{ row: a }">{{ formatMs(attemptMs(a)) }}</template></el-table-column>
                      <el-table-column label="mode" min-width="90"><template #default="{ row: a }">{{ n(pick(a, 'mode')) }}</template></el-table-column>
                      <el-table-column label="retrievalMode" min-width="120"><template #default="{ row: a }">{{ n(pick(a, 'retrievalMode')) }}</template></el-table-column>
                      <el-table-column label="gateReason" min-width="110"><template #default="{ row: a }">{{ n(pick(a, 'gateReason')) }}</template></el-table-column>
                      <el-table-column label="retrievalMs" width="100">
                        <template #default="{ row: a }">{{ formatMs(numOrNull(pick(pick(a, 'serverTimings') || {}, 'retrievalMs')) ?? timingMs(pick(a, 'serverTimings') || {}, 'retrieval', 'totalMs')) }}</template>
                      </el-table-column>
                      <el-table-column label="rerankMs" width="90">
                        <template #default="{ row: a }">{{ formatMs(numOrNull(pick(pick(a, 'serverTimings') || {}, 'rerankMs')) ?? timingMs(pick(a, 'serverTimings') || {}, 'retrieval', 'rerank')) }}</template>
                      </el-table-column>
                      <el-table-column label="gateMs" width="86">
                        <template #default="{ row: a }">{{ formatMs(numOrNull(pick(pick(a, 'serverTimings') || {}, 'gateMs')) ?? timingMs(pick(a, 'serverTimings') || {}, 'retrieval', 'gate')) }}</template>
                      </el-table-column>
                      <el-table-column label="llmMs" width="86"><template #default="{ row: a }">{{ formatMs(numOrNull(pick(pick(a, 'serverTimings') || {}, 'llmMs'))) }}</template></el-table-column>
                      <el-table-column label="persistenceMs" width="116"><template #default="{ row: a }">{{ formatMs(numOrNull(pick(pick(a, 'serverTimings') || {}, 'persistenceMs'))) }}</template></el-table-column>
                      <el-table-column label="error" min-width="140"><template #default="{ row: a }">{{ n(pick(a, 'error')) }}</template></el-table-column>
                    </el-table>
                    <div class="sec-title">LLM 回答</div>
                    <template v-if="isLlmCase(row)">
                      <div class="hint">llm_label = {{ caseLlm(row) }} · answerFull 全文</div>
                      <div class="pre answer">{{ caseAnswer(row) || '（无答案内容）' }}</div>
                      <div v-if="verdictAnswerEntries(row).length" class="detail-metrics">
                        <span v-for="e in verdictAnswerEntries(row)" :key="e.key" class="detail-m">
                          <span class="dk">verdict.answer.{{ e.key }}</span>
                          <span :class="metricClass(e.value)" :title="metricTitle(e.value)">{{ metricText(e.value) }}</span>
                        </span>
                      </div>
                      <div v-if="caseTruncated(row)" class="hint warn-text">接口只返回截断预览；全文未随报告返回。</div>
                    </template>
                    <div v-else class="hint">（无 LLM 档，非模型生成）</div>
                    <div class="sec-title">来源 sources</div>
                    <div class="pre">{{ sourcesText(row) }}</div>
                    <div v-if="caseFailure(row)" class="sec-title">失败 / 未核验原因</div>
                    <div v-if="caseFailure(row)" class="pre warn-text">{{ caseFailure(row) }}</div>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="case_id" min-width="130">
                <template #default="{ row }"><span class="mono">{{ caseId(row) }}</span></template>
              </el-table-column>
              <el-table-column label="档位" width="90">
                <template #default="{ row }">{{ caseTier(row) }}</template>
              </el-table-column>
              <el-table-column label="LLM" width="150">
                <template #default="{ row }">
                  <el-tag size="small" :type="isLlmCase(row) ? 'primary' : 'info'" effect="plain">{{ caseLlm(row) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="题" min-width="240">
                <template #default="{ row }"><span class="ellipsis" :title="caseQuestion(row)">{{ caseQuestion(row) }}</span></template>
              </el-table-column>
              <el-table-column label="命中" width="100">
                <template #default="{ row }">
                  <span :class="metricClass(caseHit(row))">{{ caseHitText(row) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="问法" width="100">
                <template #default="{ row }">{{ n(caseVariant(row)) }}</template>
              </el-table-column>
              <el-table-column label="clientMs" width="92">
                <template #default="{ row }">{{ formatMs(caseClientMs(row)) }}</template>
              </el-table-column>
              <el-table-column label="attempts" width="86">
                <template #default="{ row }">{{ caseAttempts(row).length || '—' }}</template>
              </el-table-column>
              <el-table-column label="turns" width="72">
                <template #default="{ row }">{{ n(caseTurnCount(row)) }}</template>
              </el-table-column>
              <el-table-column label="总耗时" width="100">
                <template #default="{ row }">{{ formatMs(caseTotalClientMs(row)) }}</template>
              </el-table-column>
              <el-table-column label="p50" width="86">
                <template #default="{ row }">{{ formatMs(caseRepeatClient(row, 'p50')) }}</template>
              </el-table-column>
              <el-table-column label="p95" width="86">
                <template #default="{ row }">{{ formatMs(caseRepeatClient(row, 'p95')) }}</template>
              </el-table-column>
              <el-table-column label="retrieval" width="92">
                <template #default="{ row }">{{ formatMs(caseRetrievalMs(row)) }}</template>
              </el-table-column>
              <el-table-column label="rerank" width="86">
                <template #default="{ row }">{{ formatMs(caseRerankMs(row)) }}</template>
              </el-table-column>
              <el-table-column label="gate" width="80">
                <template #default="{ row }">{{ formatMs(caseGateMs(row)) }}</template>
              </el-table-column>
              <el-table-column label="answerChars" width="104">
                <template #default="{ row }">{{ n(pick(row, 'answerChars', 'answer_chars')) }}</template>
              </el-table-column>
              <el-table-column label="error" width="90">
                <template #default="{ row }"><span class="warn-text">{{ n(pick(row, 'error')) }}</span></template>
              </el-table-column>
              <el-table-column label="sources" min-width="180">
                <template #default="{ row }"><span class="ellipsis" :title="sourcesText(row)">{{ sourcesText(row) }}</span></template>
              </el-table-column>
              <el-table-column label="失败原因" min-width="180">
                <template #default="{ row }"><span class="ellipsis warn-text" :title="caseFailure(row)">{{ caseFailure(row) }}</span></template>
              </el-table-column>
            </el-table>

            <div class="sec-title h">跨 run 对比与导出（P2）</div>
            <div class="run-bar tight">
              <el-select v-model="baselineRunId" placeholder="选择 baseline run" clearable style="width:260px">
                <el-option v-for="r in reportRunOptions.filter(x => runIdOf(x) !== runMeta.runId)" :key="runIdOf(r)" :value="runIdOf(r)"
                           :label="'#' + runIdOf(r) + ' · ' + expNameOf(r) + ' · ' + statusText(r.status)" />
              </el-select>
              <el-button :loading="comparing" :disabled="!baselineRunId" @click="loadBaseline">加载基线并对比</el-button>
              <el-button @click="exportReportJson">导出 JSON</el-button>
              <el-button @click="exportCasesCsv">导出 CSV</el-button>
              <el-button @click="printReport">打印 / 另存 PDF</el-button>
            </div>
            <div v-if="compareError" class="hint warn-text">{{ compareError }}</div>
            <template v-if="compareReport">
              <div class="hint">可比性守卫通过：config_hash、golden_sha256、score_version 均一致，且 baseline 未作废。</div>
              <el-table :data="compareRows" size="small" border class="table">
                <el-table-column prop="label" label="指标" min-width="170" />
                <el-table-column label="当前 run" width="140">
                  <template #default="{ row }">{{ row.ms ? formatMs(row.current) : metricText(row.current) }}</template>
                </el-table-column>
                <el-table-column label="baseline" width="140">
                  <template #default="{ row }">{{ row.ms ? formatMs(row.baseline) : metricText(row.baseline) }}</template>
                </el-table-column>
                <el-table-column label="delta" width="140">
                  <template #default="{ row }">{{ deltaText(row) }}</template>
                </el-table-column>
              </el-table>
            </template>
            <div v-else class="hint">选一个 baseline run 做质量 + 性能 delta；查询会校验配置/题库/判分口径，任一不同即拒绝对比。</div>

            <div class="sec-title h">Provenance · 线上报告可审计的依据</div>
            <el-descriptions :column="2" size="small" border class="prov">
              <el-descriptions-item label="golden_sha256"><span class="mono">{{ provenance.golden_sha256 || '—' }}</span></el-descriptions-item>
              <el-descriptions-item label="config_hash"><span class="mono">{{ provenance.config_hash || '—' }}</span></el-descriptions-item>
              <el-descriptions-item label="result_digest"><span class="mono">{{ provenance.result_digest || '—' }}</span></el-descriptions-item>
              <el-descriptions-item label="score_version"><span class="mono">{{ provenance.score_version || '—' }}</span></el-descriptions-item>
              <el-descriptions-item label="git_commit"><span class="mono">{{ fingerprintText(provenance.git_commit) }}</span></el-descriptions-item>
              <el-descriptions-item label="git_dirty"><span class="mono">{{ displayValue(provenance.git_dirty) }}</span></el-descriptions-item>
              <el-descriptions-item label="image_digest"><span class="mono">{{ fingerprintText(provenance.image_digest) }}</span></el-descriptions-item>
              <el-descriptions-item label="data_snapshot_sha"><span class="mono">{{ fingerprintText(provenance.data_snapshot_sha) }}</span></el-descriptions-item>
              <el-descriptions-item label="env_hash"><span class="mono">{{ fingerprintText(provenance.env_hash) }}</span></el-descriptions-item>
              <el-descriptions-item label="source_hash"><span class="mono">{{ fingerprintText(provenance.source_hash) }}</span></el-descriptions-item>
            </el-descriptions>
            <div class="hint">这四个指纹用于跨 run 比对：config_hash 相同才可比较；golden_sha256 / score_version 任一不同即口径不一致，报告不可对比；result_digest 对应逐题结果摘要。缺失显示为 “—”，不要读作 0。</div>
          </template>
          <el-empty v-else description="选择 run 并点「加载报告」" :image-size="64" />
        </el-card>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createEvalExperiment, deleteEvalExperiment, getEvalExperiments, getEvalGrid,
  getEvalRun, getEvalRunCases, getEvalRunReport, getEvalRuns, getEvalTiers,
  startEvalRun, cancelEvalRun, updateEvalExperiment, getModelProviders
} from '../api'

const TERMINAL = ['completed', 'failed', 'cancelled']

const activeTab = ref('config')
const loading = ref(false)
const saving = ref(false)
const starting = ref(false)
const pageError = ref('')
const runsError = ref('')
const gridError = ref('')
const reportError = ref('')
const gridLoading = ref(false)
const runsLoading = ref(false)
const reportLoading = ref(false)

const tiers = ref([])
const experiments = ref([])
const providers = ref([])
const llmDenied = ref(false)
const runs = ref([])
const grid = ref(null)
const report = ref(null)
const reportCases = ref([])
const reportGrid = ref(null)
const showVoidedRuns = ref(false)
const sortSlowest = ref(false)
const baselineRunId = ref(null)
const compareReport = ref(null)
const compareError = ref('')
const comparing = ref(false)

const selectedExpId = ref(null)
const runExpId = ref(null)
const selectedRunId = ref(null)
const onlyLlm = ref(false)
const dirty = ref(false)
const form = reactive(blankForm())
let suppressDirty = false

function blankForm() {
  return {
    id: null,
    name: '',
    experimentCodes: [], // [] = 全部已启用档位（后端落 NULL）
    llmProviderIds: [],  // [] = 明确零个 LLM（后端落 '{}'，仅无 LLM 档）
    includeNoLlm: true,
    qaEnabled: false,
    repeat: 1,
    warmup: 0,
    splitFilter: 'dev',
    isDefault: false
  }
}

// sync 必须在赋值同步执行完之前判定，否则 applyExperiment 里的 suppressDirty 已被复位，
// 会把"刚加载完的配置"误标成脏数据。
watch(form, () => { if (!suppressDirty) dirty.value = true }, { deep: true, flush: 'sync' })
// 零个 LLM 时强制带上「无 LLM」档：空网格会被后端拒绝建单。
// sync 同样是为了在 applyExperiment 的 suppressDirty 窗口内完成，不误标脏数据。
watch(() => form.llmProviderIds, ids => {
  if (!ids || !ids.length) form.includeNoLlm = true
}, { deep: true, flush: 'sync' })

// ------------------------------ 通用小工具 ------------------------------
function pick(obj, ...keys) {
  for (const k of keys) {
    if (obj && obj[k] !== undefined && obj[k] !== null) return obj[k]
  }
  return undefined
}
function n(v) {
  return v === null || v === undefined || v === '' ? '—' : String(v)
}
function errText(e) {
  const d = e && e.response && e.response.data
  if (d) {
    if (typeof d === 'string') return d
    if (d.message) return String(d.message)
    if (d.error) return typeof d.error === 'string' ? d.error : JSON.stringify(d.error)
  }
  return (e && e.message) || String(e)
}
function isTerminal(s) {
  return TERMINAL.indexOf(String(s || '').toLowerCase()) >= 0
}
function statusText(s) {
  return ({ pending: '等待中', running: '运行中', completed: '已完成', failed: '失败', cancelled: '已取消' })[s] || String(s || '—')
}
function statusType(s) {
  if (s === 'completed') return 'success'
  if (s === 'failed') return 'danger'
  if (s === 'cancelled') return 'info'
  return 'warning'
}
function pct(a, b) {
  if (!b || b <= 0) return 0
  return Math.min(100, Math.round((Number(a || 0) / Number(b)) * 100))
}
function runIdOf(r) {
  return pick(r, 'id', 'runId')
}
function isVoided(r) {
  const v = pick(r, 'voided')
  return v === true || v === 1 || v === 'true'
}
// run 视图的计数字段是 camelCase（trialCount/plannedTrialCount/...），
// 保留 snake_case 兜底只为兼容旧响应，不改后端契约。
function trialDone(r) { return pick(r, 'trialCount', 'trial_count') }
function trialPlanned(r) { return pick(r, 'plannedTrialCount', 'planned_trial_count') }
function caseDone(r) { return pick(r, 'executedCaseCount', 'executed_case_count') }
function casePlanned(r) { return pick(r, 'plannedCaseCount', 'planned_case_count') }
function expNameOf(r) {
  const e = experiments.value.find(x => x.id === pick(r, 'experimentId', 'experiment_id'))
  return e ? e.name : ('实验#' + pick(r, 'experimentId', 'experiment_id', '—'))
}

// null ≠ 0：视觉与文案都区分开
function isNA(v) {
  return v === null || v === undefined
}
function metricText(v) {
  if (v === undefined) return '字段未提供'
  if (v === null) return '无题可测'
  if (typeof v === 'boolean') return v ? 'true' : 'false'
  if (typeof v === 'number' && Number.isFinite(v)) return v.toFixed(3)
  return String(v)
}
function metricClass(v) {
  if (v === undefined) return 'm-missing'
  if (v === null) return 'm-na'
  if (v === 0 || v === false) return 'm-zero'
  return 'm-val'
}
function metricTitle(v) {
  if (v === undefined) return '报告未提供该字段：既不是无题可测（null），也不是测了没命中（0）'
  if (v === null) return '分母为 0：没有题可测（null），不是测了没命中（0）'
  if (v === 0 || v === false) return '测了、未命中（0）'
  return ''
}

// ------------------------------ 指标定义 ------------------------------
const coreMetrics = [
  { key: 'recall_any', label: 'recall_any', desc: '该答的题里，至少命中一个必中组的比例' },
  { key: 'recall_all', label: 'recall_all', desc: '该答的题里，命中全部必中组的比例' },
  { key: 'top1_accuracy', label: 'top1_accuracy', desc: '第一条来源就正确的比例' },
  { key: 'hit_at_1', label: 'hit_at_1', desc: '必中组落在第 1 位的比例' },
  { key: 'hit_at_3', label: 'hit_at_3', desc: '必中组落在前 3 位的比例' },
  { key: 'hit_at_5', label: 'hit_at_5', desc: '必中组落在前 5 位的比例' },
  { key: 'mrr_at_5', label: 'mrr_at_5', desc: '前 5 位必中组的平均倒数排名' },
  { key: 'ndcg_at_5', label: 'ndcg_at_5', desc: '二值 nDCG@5；与 recall_any 高度同向，勿叠加' }
]
const tierColumns = [
  { key: 'recall_any', label: 'recall_any', width: 100 },
  { key: 'recall_all', label: 'recall_all', width: 100 },
  { key: 'top1_accuracy', label: 'top1', width: 90 },
  { key: 'hit_at_1', label: 'hit@1', width: 90 },
  { key: 'hit_at_3', label: 'hit@3', width: 90 },
  { key: 'hit_at_5', label: 'hit@5', width: 90 },
  { key: 'mrr_at_5', label: 'mrr@5', width: 90 },
  { key: 'ndcg_at_5', label: 'ndcg@5', width: 90 },
  { key: 'error_rate', label: 'error_rate', width: 100 }
]

const splitOptions = computed(() => {
  const s = golden.value.bySplit
  const base = ['dev', 'heldout', 'all']
  if (s && typeof s === 'object') {
    return Array.from(new Set(base.concat(Object.keys(s))))
  }
  return base
})

// 模型列表 admin-only；viewer 用 /grid 返回的 llms[] 兜底，不至于选不了已有模型
const llmOptions = computed(() => {
  const map = new Map()
  providers.value.forEach(p => {
    if (p && p.id !== undefined && p.id !== null) {
      map.set(Number(p.id), { id: p.id, name: p.name || String(p.id), enabled: p.enabled !== false })
    }
  })
  const axis = (grid.value && grid.value.llms) || []
  axis.forEach(l => {
    if (l && l.providerId !== undefined && l.providerId !== null && !map.has(Number(l.providerId))) {
      map.set(Number(l.providerId), { id: l.providerId, name: l.label || String(l.providerId), enabled: l.enabled })
    }
  })
  return Array.from(map.values())
})
function selectAllLlm() {
  form.llmProviderIds = llmOptions.value.map(p => p.id)
}

// ------------------------------ 配置 / 网格 ------------------------------
function applyExperiment(exp) {
  suppressDirty = true
  Object.assign(form, {
    id: exp.id,
    name: exp.name || '',
    experimentCodes: Array.isArray(exp.experimentCodes) ? [...exp.experimentCodes] : [],
    llmProviderIds: Array.isArray(exp.llmProviderIds) ? [...exp.llmProviderIds] : [],
    // 与「零 LLM 必带无 LLM 档」同规则，避免加载旧配置后勾选框与提交值不一致
    includeNoLlm: (Array.isArray(exp.llmProviderIds) && exp.llmProviderIds.length)
      ? exp.includeNoLlm !== false : true,
    qaEnabled: !!exp.qaEnabled,
    repeat: exp.repeat === undefined ? 1 : Number(exp.repeat),
    warmup: exp.warmup === undefined ? 0 : Number(exp.warmup),
    splitFilter: exp.splitFilter || 'dev',
    isDefault: !!exp.isDefault
  })
  selectedExpId.value = exp.id
  runExpId.value = runExpId.value || exp.id
  dirty.value = false
  suppressDirty = false
}

function resetForm() {
  suppressDirty = true
  Object.assign(form, blankForm())
  selectedExpId.value = null
  dirty.value = false
  suppressDirty = false
  grid.value = null
  gridError.value = ''
}

async function onSelectExperiment(id) {
  if (!id) {
    resetForm()
    return
  }
  const exp = experiments.value.find(e => e.id === id)
  if (exp) applyExperiment(exp)
  await refreshGrid(id)
}

async function loadInitial() {
  loading.value = true
  pageError.value = ''
  // 逐项兜底：/system/models 是 admin-only，viewer 打不开也不能拖垮整个评测页。
  const [tierRes, expRes, providerRes] = await Promise.allSettled([
    getEvalTiers(true), getEvalExperiments(), getModelProviders()
  ])
  const failures = []
  if (tierRes.status === 'fulfilled') {
    tiers.value = Array.isArray(tierRes.value) ? tierRes.value : []
  } else {
    failures.push('档位：' + errText(tierRes.reason))
  }
  if (expRes.status === 'fulfilled') {
    experiments.value = Array.isArray(expRes.value) ? expRes.value : []
  } else {
    failures.push('实验：' + errText(expRes.reason))
  }
  if (providerRes.status === 'fulfilled') {
    llmDenied.value = false
    providers.value = (Array.isArray(providerRes.value) ? providerRes.value : [])
      .filter(p => String(p.modelType || 'LLM').toUpperCase() === 'LLM')
  } else {
    llmDenied.value = true
    providers.value = []
  }
  try {
    const def = experiments.value.find(e => e.isDefault) || experiments.value[0]
    if (def) {
      applyExperiment(def)
      await refreshGrid(def.id)
    } else {
      resetForm()
    }
    await loadRuns()
  } catch (e) {
    failures.push(errText(e))
  } finally {
    pageError.value = failures.length ? '部分数据读取失败：' + failures.join('；') : ''
    loading.value = false
  }
}

function buildBody() {
  return {
    name: String(form.name || '').trim(),
    experimentCodes: [...form.experimentCodes],
    llmProviderIds: [...form.llmProviderIds],
    // 提交前再兜一次：即使 watcher 漏触发，零 LLM 也必须带无 LLM 档
    includeNoLlm: form.llmProviderIds.length ? !!form.includeNoLlm : true,
    qaEnabled: !!form.qaEnabled,
    repeat: Number(form.repeat),
    warmup: Number(form.warmup),
    splitFilter: form.splitFilter,
    isDefault: !!form.isDefault
  }
}

async function saveExperiment(asNew) {
  if (!String(form.name || '').trim()) {
    ElMessage.warning('请填写实验名称')
    return
  }
  saving.value = true
  try {
    const body = buildBody()
    const saved = (!form.id || asNew)
      ? await createEvalExperiment(body)
      : await updateEvalExperiment(form.id, body)
    experiments.value = (await getEvalExperiments()) || []
    const id = pick(saved, 'id') || (asNew ? null : form.id)
    const row = experiments.value.find(e => e.id === id)
    if (row) applyExperiment(row)
    if (id) await refreshGrid(id)
    ElMessage.success(asNew ? '已另存为新实验' : '实验配置已保存')
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    saving.value = false
  }
}

async function removeExperiment() {
  if (!form.id) return
  try {
    await ElMessageBox.confirm(`删除实验「${form.name}」？这是逻辑删除，历史 run 不受影响。`, '确认删除', { type: 'warning' })
    await deleteEvalExperiment(form.id)
    ElMessage.success('实验已删除')
    resetForm()
    experiments.value = (await getEvalExperiments()) || []
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(errText(e))
  }
}

async function refreshGrid(id) {
  if (!id) {
    gridError.value = '请先保存实验，再预览网格（后端网格按实验 id 读取配置）'
    return
  }
  gridLoading.value = true
  gridError.value = ''
  try {
    grid.value = await getEvalGrid(id, false)
  } catch (e) {
    grid.value = null
    gridError.value = errText(e)
  } finally {
    gridLoading.value = false
  }
}

const golden = computed(() => (grid.value && grid.value.golden) || {})
const gridWarnings = computed(() => (grid.value && Array.isArray(grid.value.warnings)) ? grid.value.warnings : [])
const bySplitText = computed(() => {
  const b = golden.value.bySplit
  if (!b || typeof b !== 'object') return '—'
  return Object.keys(b).map(k => `${k}:${b[k]}`).join(' · ')
})

// ------------------------------ 执行 / 轮询 ------------------------------
const pollIds = new Set()
let pollTimer = null

function trackRun(id) {
  if (id === undefined || id === null) return
  pollIds.add(Number(id))
}
function untrackRun(id) {
  pollIds.delete(Number(id))
}
function startPolling() {
  if (pollTimer) return
  pollTimer = setInterval(() => {
    pollIds.forEach(id => pollOnce(id))
  }, 2000)
}
function stopPolling() {
  if (pollTimer) clearInterval(pollTimer)
  pollTimer = null
  pollIds.clear()
}

async function loadRuns() {
  runsLoading.value = true
  runsError.value = ''
  try {
    const data = await getEvalRuns()
    const list = Array.isArray(data) ? data
      : (data && Array.isArray(data.runs) ? data.runs
        : (data && Array.isArray(data.items) ? data.items : []))
    runs.value = list.map((r, i) => Object.assign({ _key: `${runIdOf(r)}#${i}` }, r))
    runs.value.forEach(r => {
      const id = runIdOf(r)
      if (!isTerminal(r.status)) trackRun(id)
    })
    if (!selectedRunId.value && runs.value.length) {
      const firstValid = runs.value.find(r => !isVoided(r)) || runs.value[0]
      selectedRunId.value = runIdOf(firstValid)
    }
    if (!runExpId.value && experiments.value.length) runExpId.value = experiments.value[0].id
  } catch (e) {
    runsError.value = errText(e)
  } finally {
    runsLoading.value = false
  }
}

async function pollOnce(id) {
  if (id === undefined || id === null) return
  try {
    const r = await getEvalRun(id)
    const i = runs.value.findIndex(x => runIdOf(x) === Number(id))
    if (i >= 0) runs.value.splice(i, 1, Object.assign({ _key: `${id}#r` }, r))
    if (isTerminal(r && r.status)) {
      untrackRun(id)
      ElMessage.info(`run #${id} 已${statusText(r.status)}`)
    }
  } catch (e) {
    // 服务异常立即停止该 run 的轮询并原样报错，不重试、不刷屏
    untrackRun(id)
    ElMessage.error(`轮询 run #${id} 失败：${errText(e)}`)
  }
}

async function startRun(expId) {
  if (!expId) {
    ElMessage.warning('请先选择实验')
    return
  }
  starting.value = true
  try {
    const res = await startEvalRun(expId)
    const id = pick(res, 'runId', 'id')
    ElMessage.success(`已创建评测 run #${n(id)}`)
    await loadRuns()
    if (id !== undefined) {
      trackRun(id)
      await pollOnce(id)
      activeTab.value = 'run'
      selectedRunId.value = id
    }
  } catch (e) {
    ElMessage.error(errText(e))
  } finally {
    starting.value = false
  }
}

async function cancelRun(row) {
  const id = runIdOf(row)
  try {
    await ElMessageBox.confirm(`取消 run #${n(id)}？已产生的逐题结果不可修改，取消后不可恢复。`, '确认取消', { type: 'warning' })
    const res = await cancelEvalRun(id)
    // cancel 返回 {runId, cancelAccepted}；false 时不能报"已取消"
    if (res && res.cancelAccepted === false) {
      ElMessage.warning(`run #${n(id)} 的取消未被接受（可能已到终态），请刷新状态`)
    } else {
      untrackRun(id)
      ElMessage.success('已提交取消请求')
    }
    await loadRuns()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(errText(e))
  }
}

// ------------------------------ 报告 ------------------------------
async function openReport(runId) {
  selectedRunId.value = runId
  activeTab.value = 'report'
  await loadReport(runId)
}

async function loadReport(id) {
  if (!id) return
  reportLoading.value = true
  reportError.value = ''
  reportGrid.value = null
  llmFilter.value = '' // 换 run 后清掉上一个 run 的 LLM 筛选，避免显示空表
  tierFilter.value = ''
  variantFilter.value = ''
  resultFilter.value = ''
  sortSlowest.value = false
  try {
    const rep = await getEvalRunReport(id)
    report.value = rep || {}
    let cases = rep && rep.cases
    if (!Array.isArray(cases) || !cases.length) {
      // 报告端点不携带 cases 时的兜底：走逐题端点
      cases = await getEvalRunCases(id)
    }
    reportCases.value = (Array.isArray(cases) ? cases : []).map((c, i) =>
      Object.assign({ _key: `${pick(c, 'caseId', 'case_id', 'id', '?')}#${i}` }, c))
    // 预估 vs 实际：预估来自该 run 对应实验的网格预览；失败不影响报告主体
    const expId = pick(report.value.run_meta, 'experimentId')
    if (expId) {
      try {
        reportGrid.value = await getEvalGrid(expId, false)
      } catch (e) {
        reportGrid.value = null
      }
    }
  } catch (e) {
    report.value = null
    reportCases.value = []
    reportError.value = errText(e)
  } finally {
    reportLoading.value = false
  }
}

// ------------------------------ 跨 run 对比 / 导出（P2） ------------------------------
async function loadBaseline() {
  if (!baselineRunId.value) return
  comparing.value = true
  compareError.value = ''
  compareReport.value = null
  try {
    const rep = await getEvalRunReport(baselineRunId.value)
    const baseMeta = (rep && rep.run_meta) || {}
    const curMeta = runMeta.value || {}
    const curProv = provenance.value || {}
    const baseProv = (rep && rep.provenance) || {}
    const reason = compareGuard(curMeta, curProv, baseMeta, baseProv)
    if (reason) {
      compareError.value = reason
      return
    }
    compareReport.value = rep
  } catch (e) {
    compareError.value = errText(e)
  } finally {
    comparing.value = false
  }
}
function compareGuard(curMeta, curProv, baseMeta, baseProv) {
  if (baseMeta.voided === true || baseMeta.voided === 1) return '基线 run 已作废，不能进入对比'
  if (!curMeta.configHash && !baseMeta.configHash) {
    // 报告本身不带 configHash 时用 provenance
  }
  const curConfig = curProv.config_hash
  const baseConfig = baseProv.config_hash
  if (curConfig && baseConfig && curConfig !== baseConfig) return 'config_hash 不同：配置不可比'
  const curGolden = curProv.golden_sha256
  const baseGolden = baseProv.golden_sha256
  if (curGolden && baseGolden && curGolden !== baseGolden) return 'golden_sha256 不同：题库不可比'
  const curScore = curProv.score_version
  const baseScore = baseProv.score_version
  if (curScore && baseScore && curScore !== baseScore) return 'score_version 不同：判分口径不可比'
  if (!curConfig || !baseConfig) return '缺少 config_hash，无法确认可比性'
  return ''
}
const compareRows = computed(() => {
  const base = compareReport.value
  if (!base) return []
  const curSum = summaryData.value || {}
  const baseSum = (base.summary || {}) || {}
  const rows = coreMetrics.map(m => {
    const a = numOrNull(curSum[m.key])
    const b = numOrNull(baseSum[m.key])
    return { label: m.label, current: a, baseline: b, delta: a === null || b === null ? null : a - b }
  })
  const curPerf = perfOverview.value
  const baseCases = Array.isArray(base.cases) ? base.cases : []
  const baseCaseTotals = baseCases.map(c => {
    const at = Array.isArray(c.attempts) ? c.attempts : []
    const vals = at.map(a => numOrNull(a.clientMs)).filter(v => v !== null)
    return vals.length ? vals.reduce((x, y) => x + y, 0) : null
  }).filter(v => v !== null)
  const baseWall = numOrNull((base.run_meta || {}).wallMs)
  rows.push({ label: '总墙钟', current: curPerf.wallMs, baseline: baseWall, delta: curPerf.wallMs === null || baseWall === null ? null : curPerf.wallMs - baseWall, ms: true })
  rows.push({ label: '单题 p95', current: curPerf.caseP95, baseline: statOf(baseCaseTotals, 'p95'), delta: null, ms: true })
  return rows
})
function deltaText(row) {
  if (row.delta === null || row.delta === undefined) return '—'
  const sign = row.delta > 0 ? '+' : ''
  return row.ms ? sign + formatMs(row.delta) : sign + row.delta.toFixed(3)
}

function downloadText(name, text, type) {
  const blob = new Blob([text], { type })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = name
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}
function exportReportJson() {
  if (!report.value) return
  downloadText(`eval-report-run-${runMeta.value.runId || 'unknown'}.json`, JSON.stringify(report.value, null, 2), 'application/json')
}
function csvCell(v) {
  const s = v === null || v === undefined ? '' : String(v)
  return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
}
function exportCasesCsv() {
  const header = ['caseId', 'tier', 'llm', 'variant', 'hitAt5', 'clientMs', 'totalClientMs', 'retrievalMs', 'rerankMs', 'gateMs', 'answerChars', 'error']
  const lines = [header.join(',')]
  for (const c of reportCases.value) {
    lines.push([
      caseId(c), caseTier(c), caseLlm(c), caseVariant(c),
      pick(c, 'hitAt5', 'hit_at_5'), caseClientMs(c), caseTotalClientMs(c),
      caseRetrievalMs(c), caseRerankMs(c), caseGateMs(c),
      pick(c, 'answerChars', 'answer_chars'), pick(c, 'error')
    ].map(csvCell).join(','))
  }
  downloadText(`eval-cases-run-${runMeta.value.runId || 'unknown'}.csv`, '\ufeff' + lines.join('\n'), 'text/csv;charset=utf-8')
}
function printReport() {
  window.print()
}

const summaryData = computed(() => {
  const r = report.value || {}
  const s = r.summary || r.summaryA || r.metrics || {}
  return (s.all || s.A || s) || {}
})
function metric(key) {
  const s = summaryData.value || {}
  return s[key] // 保留 undefined / null / 0 三种状态，交由 metricText 区分
}
function metricOf(row, key) {
  return pick(row, key)
}
const zeroMetrics = computed(() => {
  const z = pick(summaryData.value, 'zero_coverage_metrics') || pick(report.value, 'zero_coverage_metrics') || []
  return Array.isArray(z) ? z : []
})
const provenance = computed(() => {
  const r = report.value || {}
  const p = pick(r, 'provenance', 'fingerprints') || {}
  const s = summaryData.value || {}
  return {
    golden_sha256: pick(p, 'golden_sha256', 'goldenSha256') || pick(s, 'golden_sha256', 'goldenSha256'),
    config_hash: pick(p, 'config_hash', 'configHash') || pick(s, 'config_hash', 'configHash'),
    result_digest: pick(p, 'result_digest', 'resultDigest') || pick(s, 'result_digest', 'resultDigest'),
    score_version: pick(p, 'score_version', 'scoreVersion') || pick(s, 'score_version', 'scoreVersion'),
    git_commit: pick(p, 'git_commit', 'gitCommit'),
    git_dirty: pick(p, 'git_dirty', 'gitDirty'),
    image_digest: pick(p, 'image_digest', 'imageDigest'),
    data_snapshot_sha: pick(p, 'data_snapshot_sha', 'dataSnapshotSha'),
    env_hash: pick(p, 'env_hash', 'envHash'),
    source_hash: pick(p, 'source_hash', 'sourceHash')
  }
})
function fingerprintText(v) {
  return isNA(v) || v === '' ? '未提供' : String(v)
}

// ------------------------------ run 摘要 / 性能 ------------------------------
const runMeta = computed(() => {
  const m = pick(report.value, 'run_meta')
  return (m && typeof m === 'object') ? m : {}
})
const reportVoided = computed(() => runMeta.value.voided === true || runMeta.value.voided === 1)
const reportTrials = computed(() => {
  const t = pick(report.value, 'trials')
  return Array.isArray(t) ? t : []
})
const dataSnapshot = computed(() => {
  const d = pick(report.value, 'data_snapshot')
  return (d && typeof d === 'object') ? d : null
})
const configSnapshot = computed(() => {
  const c = pick(report.value, 'config_snapshot')
  return (c && typeof c === 'object') ? c : null
})
const reportRunOptions = computed(() => runs.value.filter(r => showVoidedRuns.value || !isVoided(r)))

function formatDuration(ms) {
  if (isNA(ms) || !Number.isFinite(Number(ms))) return '—'
  const totalSec = Math.max(0, Math.round(Number(ms) / 1000))
  const h = Math.floor(totalSec / 3600)
  const m = Math.floor((totalSec % 3600) / 60)
  const s = totalSec % 60
  if (h > 0) return `${h}h${m}m${s}s`
  if (m > 0) return `${m}m${s}s`
  return `${s}s`
}
function formatMs(v) {
  if (isNA(v) || !Number.isFinite(Number(v))) return '—'
  return `${Math.round(Number(v))} ms`
}
function numOrNull(v) {
  if (isNA(v) || v === '') return null
  const x = Number(v)
  return Number.isFinite(x) ? x : null
}
function statOf(values, key) {
  const vals = (values || []).filter(v => Number.isFinite(Number(v))).map(Number)
  if (!vals.length) return null
  if (key === 'mean') return vals.reduce((a, b) => a + b, 0) / vals.length
  if (key === 'max') return Math.max(...vals)
  const sorted = [...vals].sort((a, b) => a - b)
  const p = key === 'p50' ? 0.5 : key === 'p90' ? 0.9 : key === 'p95' ? 0.95 : 0.5
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil(p * sorted.length) - 1))
  return sorted[idx]
}
function fmtStat(v, digits = 0) {
  if (isNA(v) || !Number.isFinite(Number(v))) return '—'
  return digits ? Number(v).toFixed(digits) : String(Math.round(Number(v)))
}

function caseAttempts(c) {
  const a = pick(c, 'attempts')
  return Array.isArray(a) ? a : []
}
function attemptMs(a) {
  return numOrNull(pick(a, 'clientMs', 'client_ms'))
}
function caseTotalClientMs(c) {
  const vals = caseAttempts(c).map(attemptMs).filter(v => v !== null)
  return vals.length ? vals.reduce((a, b) => a + b, 0) : null
}
function caseTurnCount(c) {
  const turns = caseAttempts(c).map(a => numOrNull(pick(a, 'turn'))).filter(v => v !== null)
  return turns.length ? Math.max(...turns) : null
}
function caseClientMs(c) { return numOrNull(pick(c, 'clientMs', 'client_ms')) }
function caseVariant(c) {
  const direct = pick(c, 'variant')
  if (!isNA(direct)) return direct
  const v = pick(c, 'verdict')
  return v && typeof v === 'object' ? v.variant : undefined
}
function caseRepeatClient(c, key) {
  const v = pick(c, 'verdict')
  const rep = v && typeof v === 'object' ? v.repeat : null
  const cm = rep && typeof rep === 'object' ? rep.clientMs : null
  return cm && typeof cm === 'object' ? numOrNull(cm[key]) : null
}
function lastTiming(c) {
  const t = pick(c, 'timings')
  if (t && typeof t === 'object' && Object.keys(t).length) return t
  const at = caseAttempts(c)
  for (let i = at.length - 1; i >= 0; i--) {
    const st = pick(at[i], 'serverTimings', 'server_timings')
    if (st && typeof st === 'object' && Object.keys(st).length) return st
  }
  return {}
}
function timingMs(t, ...path) {
  let cur = t
  for (const p of path) {
    if (!cur || typeof cur !== 'object') return null
    cur = cur[p]
  }
  return numOrNull(cur)
}
function caseRetrievalMs(c) {
  const t = lastTiming(c)
  return numOrNull(pick(t, 'retrievalMs')) ?? timingMs(t, 'retrieval', 'totalMs')
}
function caseRerankMs(c) {
  const t = lastTiming(c)
  return numOrNull(pick(t, 'rerankMs')) ?? timingMs(t, 'retrieval', 'rerankMs') ?? timingMs(t, 'retrieval', 'rerank')
}
function caseGateMs(c) {
  const t = lastTiming(c)
  return numOrNull(pick(t, 'gateMs')) ?? timingMs(t, 'retrieval', 'gateMs') ?? timingMs(t, 'retrieval', 'gate')
}
function caseLlmMs(c) { return numOrNull(pick(lastTiming(c), 'llmMs')) }
function casePersistenceMs(c) { return numOrNull(pick(lastTiming(c), 'persistenceMs')) }
function caseChatTotalMs(c) { return numOrNull(pick(lastTiming(c), 'chatTotalMs')) }

function latencyOfTier(tier) {
  const by = pick(report.value, 'by_experiment', 'byTier') || {}
  const block = by[tier]
  return block && typeof block === 'object' ? block.latency : null
}
function latencyOfCell(key) {
  const by = pick(report.value, 'by_cell', 'byCell') || {}
  const block = by[key]
  return block && typeof block === 'object' ? block.latency : null
}
function splitCellKey(key) {
  const s = String(key)
  const i = s.lastIndexOf(' / ')
  return i < 0 ? [s, 'none'] : [s.slice(0, i), s.slice(i + 3)]
}

function attemptServerTimings(a) {
  return pick(a, 'serverTimings', 'server_timings') || {}
}
function attemptRetrievalMs(a) {
  const st = attemptServerTimings(a)
  return numOrNull(pick(st, 'retrievalMs')) ?? timingMs(st, 'retrieval', 'totalMs')
}
function attemptRerankMs(a) {
  const st = attemptServerTimings(a)
  return numOrNull(pick(st, 'rerankMs')) ?? timingMs(st, 'retrieval', 'rerankMs') ?? timingMs(st, 'retrieval', 'rerank')
}
function attemptGateMs(a) {
  const st = attemptServerTimings(a)
  return numOrNull(pick(st, 'gateMs')) ?? timingMs(st, 'retrieval', 'gateMs') ?? timingMs(st, 'retrieval', 'gate')
}
function attemptLlmMs(a) { return numOrNull(pick(attemptServerTimings(a), 'llmMs')) }
function attemptChatTotalMs(a) { return numOrNull(pick(attemptServerTimings(a), 'chatTotalMs')) }
function attemptPersistenceMs(a) { return numOrNull(pick(attemptServerTimings(a), 'persistenceMs')) }
function attemptHistoryMs(a) {
  const st = attemptServerTimings(a)
  const history = timingMs(st, 'historyMs')
  const context = timingMs(st, 'contextMs')
  return history === null && context === null ? null : (history || 0) + (context || 0)
}
function isSuccessAttempt(a) {
  return String(pick(a, 'status')).toLowerCase() === 'success'
}
function caseCat(c) {
  return pick(c, 'cat') ?? pick(pick(c, 'verdict') || {}, 'cat')
}
function isFollowup(c) { return String(caseCat(c)) === 'followup' }
function caseHitAt5(c) {
  const v = pick(c, 'verdict') || {}
  const x = pick(v, 'hitAt5', 'hit_at_5') ?? pick(c, 'hitAt5', 'hit_at_5')
  return isNA(x) ? null : x
}
function isNoLlm(v) { return String(v === undefined || v === null || v === '' ? 'none' : v).toLowerCase() === 'none' }
function llmText(v) { return isNoLlm(v) ? '无 LLM' : String(v) }

function formatLatency(ms) {
  if (isNA(ms) || !Number.isFinite(Number(ms))) return '—'
  const x = Number(ms)
  if (x < 1000) return `${Math.round(x)} ms`
  const sec = x / 1000
  if (sec < 60) {
    if (sec < 5) return sec.toFixed(2) + 's'
    return sec.toFixed(1) + 's'
  }
  return formatDuration(x)
}
function formatTrialTime(ms) {
  if (isNA(ms) || !Number.isFinite(Number(ms))) return '—'
  const x = Number(ms)
  if (x < 1000) return `${Math.round(x)} ms`
  const sec = x / 1000
  if (sec < 60) return sec.toFixed(1) + 's'
  return formatDuration(x)
}
function formatTurns(v) {
  if (isNA(v) || !Number.isFinite(Number(v))) return '—'
  const x = Number(v)
  return Math.abs(x - Math.round(x)) < 0.05 ? String(Math.round(x)) : x.toFixed(1)
}
function percentText(v, digits = 1) {
  if (isNA(v) || !Number.isFinite(Number(v))) return '无题可测'
  return `${(Number(v) * 100).toFixed(digits)}%`
}
function shareText(v, base) {
  if (isNA(v) || isNA(base) || !Number.isFinite(Number(v)) || !Number.isFinite(Number(base)) || Number(base) <= 0) return '—'
  return `${(Number(v) / Number(base) * 100).toFixed(1)}%`
}
function hitPairText(row) {
  if (row.hitAt5 === null && row.singleHitAt5 === null && row.multiHitAt5 === null) return '无题可测'
  return `${percentText(row.hitAt5)}（${percentText(row.singleHitAt5)} / ${percentText(row.multiHitAt5)}）`
}
function majorCostOf(row) {
  const base = row.clientMean
  if (isNA(base) || !Number.isFinite(Number(base)) || Number(base) <= 0) return null
  const ratio = v => (isNA(v) || !Number.isFinite(Number(v)) ? null : Number(v) / Number(base))
  const llm = ratio(row.llmMean)
  const rerank = ratio(row.rerankMean)
  const retrieval = ratio(row.retrievalMean)
  if (llm !== null && llm >= 0.4) return { label: 'LLM', pct: llm }
  if (rerank !== null && rerank >= 0.4) return { label: '精排', pct: rerank }
  if (retrieval !== null && retrieval >= 0.6) return { label: '检索', pct: retrieval }
  return { label: '固定开销', pct: null }
}
function majorCostText(row) {
  const m = majorCostOf(row)
  if (!m) return '—'
  return m.label === '固定开销' ? '固定开销' : `${m.label} ${Math.floor(m.pct * 100)}%`
}
function diagStageRows(r) {
  const rows = [
    { field: 'clientMs', label: '一次问答（外层墙钟）', value: r.clientMean },
    { field: 'chatTotalMs', label: '服务端处理', value: r.chatMean },
    { field: 'retrievalMs', label: '检索', value: r.retrievalMean },
    { field: 'rerankMs', label: '精排', value: r.rerankMean },
    { field: 'gateMs', label: '门禁', value: r.gateMean }
  ]
  if (!isNoLlm(r.llm) || (r.llmMean !== null && r.llmMean > 0)) {
    rows.push({ field: 'llmMs', label: 'LLM', value: r.llmMean })
  }
  rows.push({ field: 'persistenceMs', label: '落库', value: r.persistenceMean })
  return rows
}
function waterfallText(r) {
  const line = (prefix, label, value, shareBase) => {
    const pct = shareBase === undefined ? '' : `  ← ${shareText(value, shareBase)}`
    return `${prefix}${label} ${formatLatency(value)}${pct}`
  }
  const lines = [line('', '一次问答', r.clientMean)]
  lines.push(line('├─ ', '服务端处理', r.chatMean))
  lines.push(line('│  ├─ ', '检索', r.retrievalMean))
  lines.push(line('│  │  ├─ ', '精排', r.rerankMean, r.clientMean))
  lines.push(line('│  │  └─ ', '其他召回', r.otherRecallMean))
  if (!isNoLlm(r.llm) || (r.llmMean !== null && r.llmMean > 0)) {
    lines.push(line('│  ├─ ', 'LLM', r.llmMean, r.clientMean))
  }
  lines.push(line('│  ├─ ', '历史/上下文', r.historyMean))
  lines.push(line('│  └─ ', '落库', r.persistenceMean))
  const external = r.clientMean !== null && r.chatMean !== null ? Math.max(0, r.clientMean - r.chatMean) : null
  lines.push(line('└─ ', '外部开销', external))
  return lines.join('\n')
}

// 分档 × LLM 性能：单题指标从 cases 聚合（先算每题 sum(attempts.clientMs)）；
// 一次问答/异常优先取 by_cell 的 latency，保证与质量聚合同源。
const perfRows = computed(() => {
  const groups = new Map()
  const ensure = (key, tier, llm) => {
    if (!groups.has(key)) groups.set(key, { key, tier, llm: llm || 'none', cases: [] })
    return groups.get(key)
  }
  for (const c of reportCases.value) {
    const tier = caseTier(c)
    const llm = caseLlm(c)
    ensure(`${tier} / ${llm}`, tier, llm).cases.push(c)
  }
  for (const t of reportTrials.value) {
    const tier = t.experimentLabel
    if (!tier) continue
    const llm = t.llmLabel || 'none'
    ensure(`${tier} / ${llm}`, tier, llm)
  }
  const byCell = pick(report.value, 'by_cell', 'byCell') || {}
  for (const key of Object.keys(byCell)) {
    const [tier, llm] = splitCellKey(key)
    ensure(key, tier, llm)
  }

  const rows = []
  groups.forEach(g => {
    const cases = g.cases
    const attempts = cases.flatMap(c => caseAttempts(c))
    const success = attempts.filter(isSuccessAttempt)
    const clientVals = success.map(attemptMs).filter(v => v !== null)
    const retrievalVals = success.map(attemptRetrievalMs).filter(v => v !== null)
    const rerankVals = success.map(attemptRerankMs).filter(v => v !== null)
    const gateVals = success.map(attemptGateMs).filter(v => v !== null)
    const llmVals = success.map(attemptLlmMs).filter(v => v !== null)
    const chatVals = success.map(attemptChatTotalMs).filter(v => v !== null)
    const persistenceVals = success.map(attemptPersistenceMs).filter(v => v !== null)
    const historyVals = success.map(attemptHistoryMs).filter(v => v !== null)
    const caseTotals = cases.map(caseTotalClientMs).filter(v => v !== null)
    const singleCases = cases.filter(c => !isFollowup(c))
    const multiCases = cases.filter(isFollowup)
    const singleTotals = singleCases.map(caseTotalClientMs).filter(v => v !== null)
    const multiTotals = multiCases.map(caseTotalClientMs).filter(v => v !== null)
    const multiSuccess = multiCases.flatMap(c => caseAttempts(c)).filter(isSuccessAttempt)
    const firstTurnVals = multiSuccess
      .filter(a => numOrNull(pick(a, 'turn')) === 1)
      .map(attemptMs).filter(v => v !== null)
    const followTurnVals = multiSuccess
      .filter(a => (numOrNull(pick(a, 'turn')) ?? 1) > 1)
      .map(attemptMs).filter(v => v !== null)
    const turnCounts = multiCases.map(caseTurnCount).filter(v => v !== null)

    const latency = latencyOfCell(g.key)
    const clientStats = latency && latency.client_success ? latency.client_success : null
    const retrievalStats = latency && latency.retrieval_success ? latency.retrieval_success : null
    const trialList = reportTrials.value.filter(t =>
      String(t.experimentLabel) === String(g.tier) &&
      String(t.llmLabel || 'none') === String(g.llm))
    const trialMs = trialList.reduce((acc, t) => acc + (numOrNull(t.durationMs) || 0), 0)
    const clientMean = clientStats ? numOrNull(clientStats.mean) : statOf(clientVals, 'mean')
    const retrievalMean = retrievalStats ? numOrNull(retrievalStats.mean) : statOf(retrievalVals, 'mean')
    const rerankMean = statOf(rerankVals, 'mean')
    const row = {
      key: g.key,
      tier: g.tier,
      llm: g.llm,
      cases,
      nCases: cases.length,
      nSingle: singleCases.length,
      nMulti: multiCases.length,
      nAttempts: numOrNull(latency && latency.n_attempts) ?? attempts.length,
      nError: numOrNull(latency && latency.n_error) ?? attempts.filter(a => String(pick(a, 'status')).toLowerCase() === 'error').length,
      nTimeout: numOrNull(latency && latency.n_timeout) ?? attempts.filter(a => String(pick(a, 'status')).toLowerCase() === 'timeout').length,
      trialMs: trialList.length ? trialMs : null,
      clientMean,
      caseMean: statOf(caseTotals, 'mean'),
      singleCaseMean: statOf(singleTotals, 'mean'),
      multiCaseMean: statOf(multiTotals, 'mean'),
      chatMean: statOf(chatVals, 'mean'),
      retrievalMean,
      rerankMean,
      gateMean: statOf(gateVals, 'mean'),
      llmMean: statOf(llmVals, 'mean'),
      persistenceMean: statOf(persistenceVals, 'mean'),
      historyMean: statOf(historyVals, 'mean'),
      otherRecallMean: retrievalMean !== null && rerankMean !== null ? Math.max(0, retrievalMean - rerankMean) : null,
      avgTurns: statOf(turnCounts, 'mean'),
      firstTurnMean: statOf(firstTurnVals, 'mean'),
      followTurnMean: statOf(followTurnVals, 'mean'),
      hitAt5: rateOf(cases, caseHitAt5),
      singleHitAt5: rateOf(singleCases, caseHitAt5),
      multiHitAt5: rateOf(multiCases, caseHitAt5)
    }
    row.major = majorCostOf(row)
    rows.push(row)
  })
  rows.sort((a, b) => String(a.tier).localeCompare(String(b.tier), 'en', { numeric: true }) ||
    String(a.llm).localeCompare(String(b.llm), 'en', { numeric: true }))
  return rows
})

const perfTierList = computed(() => Array.from(new Set(perfRows.value.map(r => r.tier))))
const hasLlmColumn = computed(() => perfRows.value.some(r => !isNoLlm(r.llm)))

const repeatCount = computed(() => {
  const meta = numOrNull(runMeta.value.repeat)
  if (meta !== null) return meta
  let best = null
  for (const c of reportCases.value) {
    const at = caseAttempts(c)
    if (!at.length) continue
    const turns = new Set(at.map(a => numOrNull(pick(a, 'turn'))).filter(v => v !== null))
    const t = Math.max(1, turns.size)
    const runs = Math.round(at.length / t)
    if (runs > 0 && (best === null || runs > best)) best = runs
  }
  return best
})

const multiTurnRows = computed(() => perfRows.value.filter(r => r.nMulti > 0))
const multiTurnTier = ref('')
const multiTurnRow = computed(() => {
  const rows = multiTurnRows.value
  if (!rows.length) return null
  return rows.find(r => r.key === multiTurnTier.value) ||
    [...rows].sort((a, b) => (b.multiCaseMean ?? -1) - (a.multiCaseMean ?? -1))[0]
})
watch(multiTurnRows, rows => {
  if (!rows.length) {
    multiTurnTier.value = ''
    return
  }
  if (!rows.some(r => r.key === multiTurnTier.value)) {
    const slowest = [...rows].sort((a, b) => (b.multiCaseMean ?? -1) - (a.multiCaseMean ?? -1))[0]
    multiTurnTier.value = slowest.key
  }
}, { immediate: true })

function caseTurnQuestion(c, turn) {
  const attempts = caseAttempts(c)
  const hit = attempts.find(a => numOrNull(pick(a, 'turn')) === turn)
  return hit ? pick(hit, 'question') : null
}
const multiTurnCaseRows = computed(() => {
  const r = multiTurnRow.value
  if (!r) return []
  return r.cases.filter(isFollowup)
    .sort((a, b) => String(caseId(a)).localeCompare(String(caseId(b)), 'en', { numeric: true }))
    .map(c => {
      const turns = caseAttempts(c)
        .map(a => numOrNull(pick(a, 'turn')))
        .filter((v, i, arr) => v !== null && arr.indexOf(v) === i)
        .sort((a, b) => a - b)
      const questions = (turns.length ? turns : [1]).map(t => caseTurnQuestion(c, t) || (t === 1 ? caseQuestion(c) : '')).filter(Boolean)
      return {
        caseId: caseId(c),
        qa: questions.join(' → ') || caseQuestion(c),
        hitAt5: caseHitAt5(c),
        totalMs: caseTotalClientMs(c)
      }
    })
})

const multiTurnConclusion = computed(() => {
  const r = multiTurnRow.value
  if (!r) return '本 run 没有多轮题（cat=followup）。'
  const turns = formatTurns(r.avgTurns)
  const repeat = repeatCount.value === null ? '—' : repeatCount.value
  const first = r.firstTurnMean
  const follow = r.followTurnMean
  const turnNote = first !== null && follow !== null && follow > first * 1.15
    ? `追问轮本身更慢（${formatLatency(follow)} vs ${formatLatency(first)}）`
    : `首轮 ${formatLatency(first)}、追问轮 ${formatLatency(follow)}，慢在请求数叠加而非第二轮变慢`
  const quality = r.multiHitAt5 !== null && r.singleHitAt5 !== null && r.multiHitAt5 < r.singleHitAt5
    ? `多轮质量明显低于单轮（${percentText(r.multiHitAt5)} vs ${percentText(r.singleHitAt5)}）。`
    : `多轮与单轮质量相比：${percentText(r.multiHitAt5)} vs ${percentText(r.singleHitAt5)}。`
  return `多轮整题耗时高是因为“${turns} 轮 × ${repeat} 次重复”放大了请求数；${turnNote}；${quality}`
})

const perfOverview = computed(() => {
  const allAttempts = reportCases.value.flatMap(c => caseAttempts(c))
  const successful = allAttempts.filter(a => String(pick(a, 'status')).toLowerCase() === 'success')
  const caseTotals = reportCases.value.map(caseTotalClientMs).filter(v => v !== null)
  const formalMs = allAttempts.reduce((acc, a) => acc + (attemptMs(a) || 0), 0)
  const trialsMs = reportTrials.value.reduce((acc, t) => acc + (numOrNull(t.durationMs) || 0), 0)
  const wall = numOrNull(runMeta.value.wallMs)
  const rerank = successful.reduce((acc, a) => acc + (attemptRerankMs(a) ?? 0), 0)
  const client = successful.reduce((acc, a) => acc + (attemptMs(a) || 0), 0)
  const executed = numOrNull(runMeta.value.executedCaseCount) ?? reportCases.value.length
  return {
    wallMs: wall,
    formalMs: allAttempts.length ? formalMs : null,
    overheadMs: trialsMs && allAttempts.length ? trialsMs - formalMs : null,
    caseMean: statOf(caseTotals, 'mean'),
    caseP50: statOf(caseTotals, 'p50'),
    caseP95: statOf(caseTotals, 'p95'),
    caseMax: statOf(caseTotals, 'max'),
    nAttempts: allAttempts.length,
    nError: allAttempts.filter(a => String(pick(a, 'status')).toLowerCase() === 'error').length,
    nTimeout: allAttempts.filter(a => String(pick(a, 'status')).toLowerCase() === 'timeout').length,
    throughput: wall && wall > 0 ? executed / (wall / 60000) : null,
    rerankShare: client > 0 ? rerank / client : null
  }
})
const p95SampleSmall = computed(() => reportCases.value.length > 0 && reportCases.value.length < 20)

// 结论卡：自动汇总，标注“需人工复核”
const conclusions = computed(() => {
  const rows = tierRows.value.filter(r => !isNA(numOrNull(r.hit_at_5)))
  let best = null
  for (const r of rows) {
    const v = numOrNull(r.hit_at_5)
    if (v !== null && (!best || v > best.v)) best = { tier: r.tier, v }
  }
  const slow = [...perfRows.value].filter(r => r.caseMean !== null).sort((a, b) => b.caseMean - a.caseMean)[0]
  const gateReject = reportCases.value.filter(c => String(pick(c, 'gateReason') || '').startsWith('reject:')).length
  const errRate = reportCases.value.length
    ? reportCases.value.filter(c => !!pick(c, 'error')).length / reportCases.value.length : null
  return [
    { label: '最佳档位（hit@5 最高）', value: best ? `${best.tier}（${best.v.toFixed(3)}）` : '—' },
    { label: '最慢档位（跑完一道题均值最高）', value: slow ? `${slow.tier} / ${llmText(slow.llm)}（${formatLatency(slow.caseMean)}）` : '—' },
    { label: 'rerank 占 client 耗时', value: perfOverview.value.rerankShare === null ? '—' : `${(perfOverview.value.rerankShare * 100).toFixed(1)}%` },
    { label: '门禁拒绝题数', value: String(gateReject) },
    { label: '错误率', value: errRate === null ? '—' : `${(errRate * 100).toFixed(1)}%` },
    { label: 'LLM 答案层是否适用', value: llmAnswer.value.applicable === undefined ? '字段未提供' : String(llmAnswer.value.applicable) }
  ]
})

// 指标释义（中文）
const glossary = [
  { k: 'recall_any', d: '该答题里至少命中一个必中组；最宽松的召回口径。' },
  { k: 'recall_all', d: '该答题里命中全部必中组；比 recall_any 严格。' },
  { k: 'top1_accuracy', d: '返回的第一条来源就落在必中组内的比例。' },
  { k: 'hit@1 / 3 / 5', d: '必中组最早出现在前 1 / 3 / 5 条来源里的比例。' },
  { k: 'MRR@5', d: '前 5 条里第一个必中来源的倒数排名均值，越接近 1 越好。' },
  { k: 'nDCG@5', d: '二值 nDCG@5，与 recall_any 高度同向，不要叠加解读。' },
  { k: 'zero_source_on_refuse', d: '该拒答的题确实没有返回来源的比例。' },
  { k: 'zero_source_on_recall', d: '该召回的题返回 0 条来源的比例（异常信号）。' },
  { k: 'forbidden_source_hits', d: '返回了声明禁止来源的次数。' },
  { k: 'cross_domain_leaks', d: '跨领域/跨政策串题的次数。' },
  { k: 'null ≠ 0', d: 'null = 没有题可测（分母为 0）；0 = 测了但未命中。两者不能混读。' },
  { k: '样本边界', d: 'dev 60 题、拒答 8 题，比例指标的 ±10.9pp 波动属正常范围，小样本结论需复核。' }
]

// 按问法拆解
const variantRows = computed(() => {
  const map = new Map()
  for (const c of reportCases.value) {
    const v = caseVariant(c)
    if (isNA(v)) continue
    const key = `${caseTier(c)} / ${v}`
    if (!map.has(key)) map.set(key, [])
    map.get(key).push(c)
  }
  const out = []
  map.forEach((list, key) => {
    out.push({
      key,
      n: list.length,
      recall_any: rateOf(list, c => pick(c, 'recallAny', 'recall_any')),
      top1: rateOf(list, c => pick(c, 'top1Hit', 'top1_hit')),
      hit_at_5: rateOf(list, c => pick(c, 'hitAt5', 'hit_at_5'))
    })
  })
  out.sort((a, b) => String(a.key).localeCompare(String(b.key), 'en', { numeric: true }))
  return out
})

// 代表题横向矩阵：同一题跨档位差异最大者优先
const repMatrix = computed(() => {
  const byId = new Map()
  for (const c of reportCases.value) {
    if (isLlmCase(c)) continue
    const id = String(caseId(c))
    if (!byId.has(id)) byId.set(id, { caseId: id, question: caseQuestion(c), cells: {} })
    const e = byId.get(id)
    e.cells[String(caseTier(c))] = c
  }
  const tierList = perfTierList.value
  const rows = []
  byId.forEach(e => {
    const tiers = Object.keys(e.cells)
    if (tiers.length < 2) return
    const hits = tiers.map(t => numOrNull(pick(e.cells[t], 'hitAt5', 'hit_at_5')) ? 1 : 0)
    const spread = Math.max(...hits) - Math.min(...hits)
    const clients = tiers.map(t => caseTotalClientMs(e.cells[t]) || 0)
    const slowSpread = Math.max(...clients) - Math.min(...clients)
    rows.push({ ...e, spread, slowSpread })
  })
  rows.sort((a, b) => (b.spread - a.spread) || (b.slowSpread - a.slowSpread))
  return { tiers: tierList, rows: rows.slice(0, 8) }
})

// 门禁误伤 / 漏拒名单
const gateList = computed(() => {
  const out = []
  const byId = new Map()
  for (const c of reportCases.value) {
    if (isLlmCase(c)) continue
    const id = String(caseId(c))
    if (!byId.has(id)) byId.set(id, {})
    byId.get(id)[String(caseTier(c))] = c
  }
  for (const c of reportCases.value) {
    if (isLlmCase(c)) continue
    const reason = String(pick(c, 'gateReason') || '')
    if (reason.startsWith('reject:')) {
      out.push({ caseId: caseId(c), tier: caseTier(c), question: caseQuestion(c), kind: '门禁拒绝', reason })
    }
  }
  byId.forEach((cells, id) => {
    const e5 = cells['E5']
    const e6 = cells['E6']
    if (e5 && e6 && caseHit(e5) === true && (pick(e6, 'zeroSources') === true || numOrNull(pick(e6, 'sourcesReturned')) === 0)) {
      out.push({ caseId: id, tier: 'E5→E6', question: caseQuestion(e5), kind: 'E5 命中但 E6 被清空', reason: String(pick(e6, 'gateReason') || '') })
    }
  })
  for (const c of reportCases.value) {
    if (String(pick(c, 'expectAction') || '') !== 'refuse') continue
    const src = pick(c, 'sources')
    if (Array.isArray(src) && src.length > 0) {
      out.push({ caseId: caseId(c), tier: caseTier(c), question: caseQuestion(c), kind: '该拒但仍有来源', reason: `sources=${src.length}` })
    }
  }
  return out
})

// LLM 答案层细表：优先用后端 answer 块，缺失显示 null
const llmDetail = computed(() => {
  const a = llmAnswer.value || {}
  const llmCases = reportCases.value.filter(c => isLlmCase(c))
  const chars = llmCases.map(c => numOrNull(pick(c, 'answerChars', 'answer_chars'))).filter(v => v !== null)
  return {
    applicable: a.applicable,
    refusal_accuracy: a.refusal_accuracy,
    citation_precision: a.citation_precision,
    field_accuracy: a.field_accuracy,
    over_refusal_rate: a.over_refusal_rate,
    refuse_no_marker: a.refuse_no_marker,
    avgAnswerChars: chars.length ? chars.reduce((x, y) => x + y, 0) / chars.length : null
  }
})

// 配置快照：每 trial 的 18 键，突出与第一个 trial 不同的键
const configTrials = computed(() => {
  const list = pick(configSnapshot.value, 'trials')
  if (!Array.isArray(list)) return []
  const base = list[0] && list[0].overrides ? list[0].overrides : {}
  return list.map((t, i) => {
    const ov = (t && t.overrides) || {}
    const keys = Array.from(new Set([...Object.keys(base), ...Object.keys(ov)])).sort()
    return {
      key: `${t.experimentLabel || i}-${t.llmLabel || 'none'}`,
      label: `${t.experimentLabel || '?'} / ${t.llmLabel || 'none'}`,
      effectivePath: t.effectivePath,
      inactiveOverrides: Array.isArray(t.inactiveOverrides) ? t.inactiveOverrides : [],
      keys: keys.map(k => ({
        key: k,
        value: ov[k],
        diff: JSON.stringify(base[k]) !== JSON.stringify(ov[k])
      }))
    }
  })
})

function displayValue(v) {
  if (v === undefined) return '字段未提供'
  if (v === null) return 'null'
  if (typeof v === 'boolean') return String(v)
  if (typeof v === 'object') return JSON.stringify(v)
  return String(v)
}

// ------------------------------ LLM 回答总论 ------------------------------
// 后端并行新增字段：undefined 时全部走既有三态函数显示「字段未提供」，不抛错。
const llmSummary = computed(() => {
  const r = report.value || {}
  const s = pick(r, 'llm_answer_summary', 'llmAnswerSummary')
  return (s && typeof s === 'object') ? s : {}
})
const llmSummaryProvided = computed(() => Object.keys(llmSummary.value).length > 0)
const llmAnswer = computed(() => {
  const a = pick(llmSummary.value, 'answer')
  return (a && typeof a === 'object') ? a : {}
})
const llmAnswerMetrics = [
  { key: 'refusal_accuracy', label: 'refusal_accuracy', desc: '拒答题里正确拒答的比例' },
  { key: 'citation_precision', label: 'citation_precision', desc: '引用有效率' },
  { key: 'field_accuracy', label: 'field_accuracy', desc: '字段命中率' },
  { key: 'over_refusal_rate', label: 'over_refusal_rate', desc: '该答题里误拒答的比例' }
]
function answerMetric(key) {
  return pick(llmAnswer.value, key)
}

function rateOf(rows, getter) {
  const vals = rows.map(getter).filter(v => !isNA(v))
  if (!vals.length) return null
  return vals.filter(v => v === true || v === 1 || v === 'true').length / vals.length
}
function meanOf(rows, getter) {
  const vals = rows.map(getter).filter(v => !isNA(v) && Number.isFinite(Number(v))).map(Number)
  if (!vals.length) return null
  return vals.reduce((a, b) => a + b, 0) / vals.length
}

// 报告若未给 byTier 分组，就从逐题明细按档位实时聚合（口径与 Aggregates.rate 一致：null 不进分母）
function computeTierRows(rows) {
  const map = new Map()
  for (const c of rows) {
    const tier = pick(c, 'experimentLabel', 'tier', 'tierCode', 'experiment_code', 'experiment') || '未标注档位'
    if (!map.has(tier)) map.set(tier, [])
    map.get(tier).push(c)
  }
  const out = []
  map.forEach((list, tier) => {
    out.push({
      tier,
      n_cases: list.length,
      recall_any: rateOf(list, c => pick(c, 'recallAny', 'recall_any')),
      recall_all: rateOf(list, c => pick(c, 'recallAll', 'recall_all')),
      top1_accuracy: rateOf(list, c => pick(c, 'top1Hit', 'top1_hit', 'top1Accuracy', 'top1_accuracy')),
      hit_at_1: rateOf(list, c => pick(c, 'hitAt1', 'hit_at_1')),
      hit_at_3: rateOf(list, c => pick(c, 'hitAt3', 'hit_at_3')),
      hit_at_5: rateOf(list, c => pick(c, 'hitAt5', 'hit_at_5')),
      mrr_at_5: meanOf(list, c => pick(c, 'mrrAt5', 'mrr_at_5')),
      ndcg_at_5: meanOf(list, c => pick(c, 'ndcgAt5', 'ndcg_at_5')),
      error_rate: list.length ? list.filter(c => !!pick(c, 'error')).length / list.length : null
    })
  })
  out.sort((a, b) => String(a.tier).localeCompare(String(b.tier), 'en', { numeric: true }))
  return out
}

const tierRows = computed(() => {
  const r = report.value || {}
  // 后端最终键名是 by_experiment，byTier 只是别名；按最终键名优先取
  const src = pick(r, 'by_experiment', 'byExperiment', 'byTier', 'by_tier', 'tiers', 'summaryByTier', 'groups')
  if (src) {
    if (Array.isArray(src)) {
      return src.map(v => Object.assign({ tier: pick(v, 'tier', 'experimentLabel', 'code', 'name') || '未标注档位' }, v))
    }
    if (typeof src === 'object') {
      return Object.keys(src).map(k => Object.assign({ tier: pick(src[k], 'tier', 'experimentLabel', 'code') || k }, src[k]))
    }
  }
  return computeTierRows(reportCases.value)
})

// by_cell 是后端并行新增的分档位×LLM 分组；缺失时前端按两个轴实时聚合。
function computeCellRows(rows) {
  const map = new Map()
  for (const c of rows) {
    const key = String(caseTier(c)) + ' / ' + String(caseLlm(c))
    if (!map.has(key)) map.set(key, [])
    map.get(key).push(c)
  }
  const out = []
  map.forEach((list, cell) => {
    out.push({
      cell,
      n_cases: list.length,
      recall_any: rateOf(list, c => pick(c, 'recallAny', 'recall_any')),
      recall_all: rateOf(list, c => pick(c, 'recallAll', 'recall_all')),
      top1_accuracy: rateOf(list, c => pick(c, 'top1Hit', 'top1_hit', 'top1Accuracy', 'top1_accuracy')),
      hit_at_1: rateOf(list, c => pick(c, 'hitAt1', 'hit_at_1')),
      hit_at_3: rateOf(list, c => pick(c, 'hitAt3', 'hit_at_3')),
      hit_at_5: rateOf(list, c => pick(c, 'hitAt5', 'hit_at_5')),
      mrr_at_5: meanOf(list, c => pick(c, 'mrrAt5', 'mrr_at_5')),
      ndcg_at_5: meanOf(list, c => pick(c, 'ndcgAt5', 'ndcg_at_5')),
      error_rate: list.length ? list.filter(c => !!pick(c, 'error')).length / list.length : null
    })
  })
  out.sort((a, b) => String(a.cell).localeCompare(String(b.cell), 'en', { numeric: true }))
  return out
}
const cellRows = computed(() => {
  const r = report.value || {}
  const src = pick(r, 'by_cell', 'byCell')
  if (src) {
    if (Array.isArray(src)) {
      return src.map(v => Object.assign({ cell: pick(v, 'cell', 'key', 'name') || '未标注组合' }, v))
    }
    if (typeof src === 'object') {
      return Object.keys(src).map(k => Object.assign({ cell: pick(src[k], 'cell', 'key') || k }, src[k]))
    }
  }
  return computeCellRows(reportCases.value)
})

// LLM 筛选：选项从本 run 的 cases 去重，不选 = 全部
const llmFilter = ref('')
const tierFilter = ref('')
const variantFilter = ref('')
const resultFilter = ref('')
const llmLabelOptions = computed(() => Array.from(new Set(reportCases.value.map(c => caseLlm(c)))))
const tierFilterOptions = computed(() => Array.from(new Set(reportCases.value.map(c => caseTier(c)))))
const variantFilterOptions = computed(() => Array.from(new Set(reportCases.value.map(c => caseVariant(c)).filter(v => !isNA(v)))))
const visibleCases = computed(() => {
  let list = reportCases.value
  if (onlyLlm.value) list = list.filter(c => isLlmCase(c))
  if (llmFilter.value) list = list.filter(c => caseLlm(c) === llmFilter.value)
  if (tierFilter.value) list = list.filter(c => String(caseTier(c)) === String(tierFilter.value))
  if (variantFilter.value) list = list.filter(c => String(caseVariant(c)) === String(variantFilter.value))
  if (resultFilter.value === 'hit') list = list.filter(c => caseHit(c) === true)
  if (resultFilter.value === 'miss') list = list.filter(c => caseHit(c) === false)
  if (resultFilter.value === 'na') list = list.filter(c => caseHit(c) === null)
  if (resultFilter.value === 'error') list = list.filter(c => !!pick(c, 'error'))
  if (sortSlowest.value) {
    list = [...list].sort((a, b) => (caseTotalClientMs(b) ?? -1) - (caseTotalClientMs(a) ?? -1))
  }
  return list
})

function caseId(c) { return pick(c, 'caseId', 'case_id', 'id', '—') }
function caseTier(c) { return pick(c, 'experimentLabel', 'tier', 'tierCode', 'experiment_code', '—') }
function caseLlm(c) { return pick(c, 'llmLabel', 'llm_label', 'none') || 'none' }
function isLlmCase(c) { return String(caseLlm(c)).toLowerCase() !== 'none' }
function caseQuestion(c) { return pick(c, 'question', 'query', 'text') || '' }
function caseAnswer(c) {
  // V23 的 answer_full 是判分唯一输入；无全文时退回预览并明示截断
  return pick(c, 'answerFull', 'answer_full', 'answer', 'answerPreview', 'answer_preview') || ''
}
function caseTruncated(c) {
  return !pick(c, 'answerFull', 'answer_full', 'answer') && (c.answerTruncated === true || c.answer_truncated === true)
}
function caseHit(c) {
  const v = pick(c, 'recallAny', 'recall_any', 'hit', 'top1Hit', 'top1_hit')
  return isNA(v) ? null : (v === true || v === 1 || v === 'true')
}
function caseHitText(c) {
  const v = caseHit(c)
  return v === null ? '无题可测' : (v ? '命中' : '未命中')
}
// 逐题详细召回指标：与后端 CaseVerdict 字段名对齐，camelCase 优先、snake_case 兜底
const caseMetricDefs = [
  { key: 'top1Hit', label: 'top1Hit' },
  { key: 'hitAt1', label: 'hitAt1' },
  { key: 'hitAt3', label: 'hitAt3' },
  { key: 'hitAt5', label: 'hitAt5' },
  { key: 'mrrAt5', label: 'mrrAt5' },
  { key: 'ndcgAt5', label: 'ndcgAt5' }
]
function caseMetric(c, key) {
  // 显式别名：top1Hit 的 snake 是 top1_hit，不是机械替换得到的 top_1_hit
  const alias = {
    top1Hit: 'top1_hit', hitAt1: 'hit_at_1', hitAt3: 'hit_at_3',
    hitAt5: 'hit_at_5', mrrAt5: 'mrr_at_5', ndcgAt5: 'ndcg_at_5'
  }
  return pick(c, key, alias[key])
}
// 逐题 verdict.answer 是后端并行新增字段；有就展示它的标量指标，没有只显示全文
function caseAnswerVerdict(c) {
  const v = pick(c, 'verdict', 'caseVerdict')
  return (v && typeof v === 'object') ? v.answer : undefined
}
function verdictAnswerEntries(c) {
  const a = caseAnswerVerdict(c)
  if (!a || typeof a !== 'object') return []
  return Object.keys(a)
    .filter(k => a[k] !== null && typeof a[k] !== 'object')
    .map(k => ({ key: k, value: a[k] }))
}
function caseFailure(c) {
  const parts = []
  const err = pick(c, 'error')
  const fr = pick(c, 'observedFailureReason', 'failureReason', 'failure_reason')
  const ur = pick(c, 'unverifiedReason', 'unverified_reason')
  if (err) parts.push('error: ' + err)
  // 后端通过题的 failureReason 是 "pass"，不是失败原因，不能显示成失败
  if (fr && String(fr).toLowerCase() !== 'pass' && String(fr).toLowerCase() !== 'none') parts.push(String(fr))
  if (ur) parts.push('未核验: ' + String(ur))
  return parts.join(' | ')
}
function sourcesText(c) {
  const s = pick(c, 'sources', 'sourceIds', 'goldSources')
  if (Array.isArray(s)) {
    return s.map(x => {
      if (x === null || x === undefined) return ''
      // sources 已由服务端从 JSONB 解析成数组/对象，前端不再 parse；
      // 元素形状未知的 object 兜底显示紧凑 JSON，避免 "[object Object]" 看不出是哪条来源
      if (typeof x === 'object') {
        return String(pick(x, 'id', 'code', 'title', 'docId', 'sourceId', 'policyId', 'chunkId', 'name', 'text') || JSON.stringify(x))
      }
      return String(x)
    }).filter(Boolean).join('、')
  }
  return s === undefined ? '' : String(s)
}

onMounted(() => {
  loadInitial()
  startPolling()
})
onBeforeUnmount(stopPolling)
</script>

<style scoped>
.wrap { max-width: 1500px; }
.head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.alert { margin-bottom: 14px; }
.tabs :deep(.el-tabs__header) { margin-bottom: 14px; }
.card { margin-bottom: 6px; }
.card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.dirty { color: #b88230; font-size: 12px; }
.hint { color: var(--muted); font-size: 12px; line-height: 1.6; }
.hint.inline { margin-left: 10px; }
.warn-text { color: #b88230 !important; }
.dirty-tip { margin-bottom: 10px; }
.choices { display: flex; flex-wrap: wrap; gap: 4px 16px; }
.choice { display: flex; align-items: center; gap: 6px; min-width: 190px; }
.no-llm { margin-top: 6px; }
.llm-row { display: flex; align-items: flex-start; gap: 8px; }
.detail-metrics { display: flex; flex-wrap: wrap; gap: 6px 14px; padding: 8px 10px; background: #fff; border: 1px solid var(--line); border-radius: 6px; }
.detail-m { display: inline-flex; align-items: center; gap: 6px; font-size: 12px; }
.detail-m .dk { color: var(--muted); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
.metrics { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
.metrics.core { grid-template-columns: repeat(4, 1fr); margin-bottom: 10px; }
.m { background: #f7f9fc; border: 1px solid var(--line); border-radius: 8px; padding: 9px 11px; display: flex; flex-direction: column; gap: 3px; }
.m-k { color: var(--muted); font-size: 12px; }
.m-v { font-size: 17px; font-weight: 650; }
.basis { color: var(--muted); font-size: 11.5px; line-height: 1.6; margin: 10px 0; padding: 8px 10px; background: #f7f9fc; border-radius: 6px; }
.sec-title { font-size: 13px; font-weight: 650; margin: 14px 0 8px; }
.sec-title.h { margin-top: 18px; font-size: 14px; }
.axis { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin-bottom: 8px; }
.axis-k { color: var(--muted); font-size: 12px; width: 42px; flex: none; }
.chip { margin-right: 4px; }
.warn-block { margin-top: 12px; }
.warn { margin-bottom: 8px; white-space: normal; }
.kv { display: flex; gap: 8px; font-size: 12px; padding: 3px 0; }
.kv > span:first-child { color: var(--muted); width: 74px; flex: none; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 12px; }
.ellipsis { display: inline-block; max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; vertical-align: bottom; }
.run-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; }
.run-bar.tight { margin: 0; }
.table { width: 100%; margin-top: 8px; }
.tiny { color: var(--muted); font-size: 11px; }
.legend { display: flex; gap: 16px; font-size: 12px; color: var(--muted); margin-bottom: 8px; }
.legend-item { display: inline-flex; align-items: center; gap: 5px; }
.swatch { width: 10px; height: 10px; border-radius: 2px; display: inline-block; }
.swatch.na { background: #e6ebf2; border: 1px dashed #9aa8ba; }
.swatch.zero { background: #f5c7a9; }
.m-na { color: #8a97a8; font-style: italic; border-bottom: 1px dashed #9aa8ba; }
.m-missing { color: #9099a6; border-bottom: 1px dotted #c0c8d2; }
.m-zero { color: #b26a00; }
.m-val { color: var(--ink); }
.zero-list { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 10px; }
.case-expand { padding: 4px 10px 12px; background: #fafbfd; }
.pre { white-space: pre-wrap; word-break: break-word; font-size: 12.5px; line-height: 1.65; padding: 8px 10px; background: #fff; border: 1px solid var(--line); border-radius: 6px; max-height: 320px; overflow: auto; }
.pre.answer { max-height: 420px; }
.waterfall { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; white-space: pre; overflow-x: auto; }
.prov { margin-top: 8px; }
.sum-card { border: 1px solid var(--line); border-radius: 8px; padding: 10px 12px; background: #fbfcfe; }
.sum-card.voided { border-color: #e6a23c; background: #fdf6ec; }
.sum-head { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 8px; }
.sum-title { font-weight: 650; font-size: 14px; }
.glossary { margin: 4px 0 10px; }
.glossary-k { width: 190px; flex: none; }
.cfg-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 2px 18px; margin-top: 6px; }
.cfg-kv.diff > span:last-child { color: #b88230; font-weight: 600; }
.cfg-kv { border-bottom: 1px dashed #eef1f5; }
</style>
