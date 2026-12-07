<template>
  <div class="usage">
    <div class="head">
      <div class="head-text">
        <h2 class="pt">词元用量</h2>
        <p class="pdesc">{{ note }}</p>
      </div>
      <div class="filters">
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          range-separator="至"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          :clearable="false"
          size="small"
          class="date"
          @change="load" />
        <el-select
          v-model="userId"
          size="small"
          clearable
          placeholder="全部用户"
          class="user-select"
          @change="load">
          <el-option v-for="u in users" :key="u.id" :label="u.displayName" :value="u.id" />
        </el-select>
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
        <el-button size="small" type="primary" plain :disabled="!details.length" @click="exportCsv">
          导出 CSV
        </el-button>
      </div>
    </div>

    <div class="kpis">
      <el-card v-for="c in cards" :key="c.label" shadow="never" class="kpi">
        <div class="kpi-l">{{ c.label }}</div>
        <div class="kpi-v" :class="{ muted: c.muted }">{{ c.value }}<small v-if="c.unit">{{ c.unit }}</small></div>
        <div class="kpi-sub">{{ c.sub }}</div>
      </el-card>
    </div>

    <el-row :gutter="14" class="row">
      <el-col :span="14">
        <el-card shadow="never" class="chart-card">
          <template #header>
            <div class="card-head">
              <span>Token 按日趋势</span>
              <span class="tip">自 {{ tokenSinceText }} 起统计，之前日期留空（不画 0）</span>
            </div>
          </template>
          <div class="chart-wrap">
            <div ref="tokenChartEl" class="chart"></div>
            <div v-if="!hasTokenSeries" class="chart-empty">该区间无 token 采集数据</div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="10">
        <el-card shadow="never" class="chart-card">
          <template #header>
            <div class="card-head">
              <span>按 Purpose 分布</span>
              <span class="tip">按 token 占比</span>
            </div>
          </template>
          <div class="chart-wrap">
            <div ref="purposeChartEl" class="chart"></div>
            <div v-if="!hasPurposeData" class="chart-empty">该区间无 token 采集数据</div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="14" class="row">
      <el-col :span="14">
        <el-card shadow="never" class="chart-card">
          <template #header>
            <div class="card-head">
              <span>调用次数 &amp; 成本趋势</span>
              <el-tag v-if="!hasCost" size="small" type="info" effect="plain">成本单价未配置</el-tag>
            </div>
          </template>
          <div class="chart-wrap">
            <div ref="callChartEl" class="chart"></div>
            <div v-if="!daily.some(d => d.calls > 0)" class="chart-empty">该区间无调用记录</div>
          </div>
        </el-card>
      </el-col>
      <el-col :span="10">
        <el-card shadow="never" class="chart-card">
          <template #header>
            <div class="card-head">
              <span>按人 Token 排行</span>
              <span class="tip">消耗度 = 该用户 token / 总量</span>
            </div>
          </template>
          <div class="chart-wrap">
            <div ref="userChartEl" class="chart user-chart"></div>
            <div v-if="!hasUserTokenData" class="chart-empty">该区间无按人 token 数据</div>
          </div>
          <div v-if="userRows.length" class="ulist">
            <div v-for="u in userRows" :key="u.userId" class="urow">
              <span class="uname" :title="userName(u.userId)">{{ userName(u.userId) }}</span>
              <span class="ubar"><i :style="{ width: userShare(u) + '%' }"></i></span>
              <span class="uval">{{ fmtNum(u.tokens) }}</span>
              <span class="upct">{{ userShare(u).toFixed(1) }}%</span>
            </div>
            <div class="unote">未携带用户身份的调用（如系统触发）不计入按人排行</div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="detail-card">
      <template #header>
        <div class="card-head">
          <span>调用明细</span>
          <span class="tip">最近 {{ details.length }} 条（最多 1000 条），导出内容与当前筛选一致</span>
        </div>
      </template>
      <el-table v-loading="loading" :data="pagedDetails" size="small" max-height="360" class="detail-table">
        <el-table-column label="时间" width="155">
          <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="用户" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ userName(row.userId) }}</template>
        </el-table-column>
        <el-table-column label="purpose" width="110">
          <template #default="{ row }">{{ purposeLabel(row.purpose) }}</template>
        </el-table-column>
        <el-table-column prop="model" label="模型" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ row.model || '—' }}</template>
        </el-table-column>
        <el-table-column label="Token（入 / 出 / 合计）" width="185">
          <template #default="{ row }">
            <span v-if="row.totalTokens != null || row.promptTokens != null || row.completionTokens != null">
              {{ fmtNum(row.promptTokens) }} / {{ fmtNum(row.completionTokens) }} / {{ fmtNum(row.totalTokens) }}
            </span>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="时延" width="90">
          <template #default="{ row }">{{ row.latencyMs == null ? '—' : fmtNum(row.latencyMs) + ' ms' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag v-if="row.success === 1" size="small" type="success">成功</el-tag>
            <el-tag v-else-if="row.success === 0" size="small" type="danger">失败</el-tag>
            <el-tag v-else size="small" type="info">未记录</el-tag>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="该区间无调用记录" :image-size="60" />
        </template>
      </el-table>
      <div v-if="details.length > pageSize" class="pager">
        <el-pagination
          v-model:current-page="page"
          :page-size="pageSize"
          :total="details.length"
          layout="total, prev, pager, next"
          small
          background />
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import {
  AxisPointerComponent,
  GridComponent,
  LegendComponent,
  MarkLineComponent,
  TooltipComponent
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { getLlmUsage, getLlmUsageDetails } from '../api'
import { session } from '../session'

echarts.use([
  LineChart, BarChart, PieChart,
  GridComponent, TooltipComponent, LegendComponent,
  AxisPointerComponent, MarkLineComponent, CanvasRenderer
])

const PURPOSE_LABELS = { decompose: '政策拆解', chat: '对话助手', analyze: 'AI归因' }
const MAX_DETAILS = 1000
const pageSize = 20

const data = ref(null)
const details = ref([])
const loading = ref(false)
const page = ref(1)
const userId = ref(null)

const tokenChartEl = ref(null)
const callChartEl = ref(null)
const purposeChartEl = ref(null)
const userChartEl = ref(null)
let tokenChart = null
let callChart = null
let purposeChart = null
let userChart = null

function isoDate(d) {
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

const today = new Date()
const start = new Date(today)
start.setDate(today.getDate() - 6)
const dateRange = ref([isoDate(start), isoDate(today)])

const users = computed(() => session.users || [])
const nameMap = computed(() => Object.fromEntries(users.value.map(u => [u.id, u.displayName])))
const daily = computed(() => data.value?.daily || [])
const userRows = computed(() => {
  const rows = [...(data.value?.byUser || [])]
  return rows.sort((a, b) => {
    if (a.tokens == null && b.tokens == null) return (b.calls || 0) - (a.calls || 0)
    if (a.tokens == null) return 1
    if (b.tokens == null) return -1
    return b.tokens - a.tokens
  })
})
const tokenSinceText = computed(() => data.value?.tokenSince || '暂无采集')
const note = computed(() => data.value?.tokenSince
  ? `LLM 调用口径 · token 自 ${data.value.tokenSince} 起统计；调用次数含改造前历史，成本单价未配置时显示 —`
  : 'LLM 调用口径 · 暂无 token 采集数据；调用次数含改造前历史，成本单价未配置时显示 —')
const hasTokenSeries = computed(() => daily.value.some(d => d.tokens != null))
const hasPurposeData = computed(() => (data.value?.byPurpose || []).some(p => p.tokens != null && p.tokens > 0))
const hasUserTokenData = computed(() => userRows.value.some(u => u.tokens != null && u.tokens > 0))
const hasCost = computed(() => daily.value.some(d => d.costCNY != null))
const pagedDetails = computed(() => {
  const begin = (page.value - 1) * pageSize
  return details.value.slice(begin, begin + pageSize)
})

const cards = computed(() => {
  const s = data.value?.summary || {}
  const hasToken = s.totalTokens != null
  return [
    {
      label: 'Token 总量',
      value: fmtNum(s.totalTokens),
      unit: hasToken ? 'tokens' : '',
      sub: hasToken ? `输入 ${fmtNum(s.promptTokens)} · 输出 ${fmtNum(s.completionTokens)}` : '该区间无 token 采集数据',
      muted: !hasToken
    },
    {
      label: 'LLM 调用次数',
      value: fmtNum(s.callCount),
      unit: '次',
      sub: s.successRate == null ? '成功率 —' : `成功率 ${(s.successRate * 100).toFixed(1)}%`,
      muted: false
    },
    {
      label: '总成本',
      value: s.costCNY == null ? '—' : fmtCost(s.costCNY),
      unit: s.costCNY == null ? '' : 'CNY',
      sub: s.costCNY == null ? '单价未配置，按实际 usage 无法计价' : '按配置单价计算',
      muted: s.costCNY == null
    },
    {
      label: '活跃用户',
      value: fmtNum(s.activeUsers),
      unit: '人',
      sub: '按 user_id 去重（不含无身份调用）',
      muted: false
    },
    {
      label: '人均 Token',
      value: fmtNum(s.avgTokensPerUser),
      unit: hasToken ? 'tokens' : '',
      sub: hasToken ? 'token 总量 / 活跃用户' : '该区间无 token 采集数据',
      muted: !hasToken
    }
  ]
})

function fmtNum(v) {
  return v == null ? '—' : Number(v).toLocaleString('zh-CN')
}

function fmtCost(v) {
  if (v == null) return '—'
  const n = Number(v)
  if (n === 0) return '0'
  if (Math.abs(n) < 1) return n.toFixed(4)
  return n.toLocaleString('zh-CN', { maximumFractionDigits: 4 })
}

function shortNum(v) {
  const n = Number(v)
  if (!isFinite(n)) return ''
  if (Math.abs(n) >= 1e8) return `${(n / 1e8).toFixed(1).replace(/\.0$/, '')}亿`
  if (Math.abs(n) >= 1e4) return `${(n / 1e4).toFixed(1).replace(/\.0$/, '')}万`
  return String(n)
}

function fmtTime(s) {
  return s ? String(s).replace('T', ' ').slice(0, 19) : '—'
}

function purposeLabel(p) {
  if (!p) return '未标注'
  return PURPOSE_LABELS[p] || p
}

function userName(id) {
  if (id == null) return '系统触发'
  return nameMap.value[id] || `用户#${id}`
}

function userShare(u) {
  const total = data.value?.summary?.totalTokens
  if (!total || total <= 0 || u.tokens == null) return 0
  return Math.min(100, (u.tokens / total) * 100)
}

async function load() {
  if (!dateRange.value || dateRange.value.length !== 2) return
  const [from, to] = dateRange.value
  const params = { from, to }
  if (userId.value != null && userId.value !== '') params.userId = userId.value

  loading.value = true
  try {
    const [usage, rows] = await Promise.all([
      getLlmUsage(params),
      getLlmUsageDetails({ ...params, limit: MAX_DETAILS })
    ])
    data.value = usage
    details.value = rows || []
    page.value = 1
    await nextTick()
    renderCharts()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '用量数据加载失败')
  } finally {
    loading.value = false
  }
}

function initCharts() {
  tokenChart = echarts.init(tokenChartEl.value)
  callChart = echarts.init(callChartEl.value)
  purposeChart = echarts.init(purposeChartEl.value)
  userChart = echarts.init(userChartEl.value)
  window.addEventListener('resize', resizeCharts)
}

function resizeCharts() {
  tokenChart?.resize()
  callChart?.resize()
  purposeChart?.resize()
  userChart?.resize()
}

function renderCharts() {
  if (!data.value) return
  tokenChart?.setOption(tokenOption(), true)
  callChart?.setOption(callOption(), true)
  purposeChart?.setOption(purposeOption(), true)
  userChart?.setOption(userOption(), true)
}

function tokenOption() {
  const rows = daily.value
  const dates = rows.map(r => r.date)
  const option = {
    grid: { left: 58, right: 22, top: 28, bottom: 34 },
    tooltip: {
      trigger: 'axis',
      formatter: (ps) => {
        const row = rows[ps[0].dataIndex]
        const token = row.tokens == null ? '未采集' : `${fmtNum(row.tokens)} tokens`
        return `${row.date}<br/>Token：${token}<br/>调用：${fmtNum(row.calls)} 次`
      }
    },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: dates,
      axisLabel: { color: '#8b99ad', fontSize: 11 }
    },
    yAxis: {
      type: 'value',
      axisLabel: { color: '#8b99ad', fontSize: 11, formatter: shortNum },
      splitLine: { lineStyle: { color: '#eef1f6' } }
    },
    series: [{
      name: 'Token',
      type: 'line',
      data: rows.map(r => r.tokens),
      connectNulls: false,
      symbol: 'circle',
      symbolSize: 5,
      lineStyle: { width: 2, color: '#2C75B8' },
      itemStyle: { color: '#2C75B8' },
      areaStyle: {
        color: {
          type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
          colorStops: [
            { offset: 0, color: 'rgba(44,117,184,.18)' },
            { offset: 1, color: 'rgba(44,117,184,0)' }
          ]
        }
      }
    }]
  }
  const since = data.value?.tokenSince
  if (since && dates.includes(since)) {
    option.series[0].markLine = {
      symbol: 'none',
      lineStyle: { color: '#E08A1E', type: 'dashed' },
      label: { formatter: 'token 起统计', color: '#E08A1E', fontSize: 10 },
      data: [{ xAxis: since }]
    }
  }
  return option
}

function callOption() {
  const rows = daily.value
  const dates = rows.map(r => r.date)
  const option = {
    grid: { left: 52, right: hasCost.value ? 62 : 20, top: 34, bottom: 34 },
    legend: {
      top: 0,
      right: 10,
      itemWidth: 12,
      itemHeight: 8,
      textStyle: { fontSize: 11, color: '#6d7d92' },
      data: hasCost.value ? ['调用次数', '成本'] : ['调用次数']
    },
    tooltip: {
      trigger: 'axis',
      formatter: (ps) => {
        const row = rows[ps[0].dataIndex]
        const cost = row.costCNY == null ? '—' : `${fmtCost(row.costCNY)} CNY`
        return `${row.date}<br/>调用：${fmtNum(row.calls)} 次<br/>成本：${cost}`
      }
    },
    xAxis: {
      type: 'category',
      data: dates,
      axisLabel: { color: '#8b99ad', fontSize: 11 }
    },
    yAxis: [{
      type: 'value',
      name: '次数',
      nameTextStyle: { color: '#8b99ad', fontSize: 10 },
      axisLabel: { color: '#8b99ad', fontSize: 11 },
      splitLine: { lineStyle: { color: '#eef1f6' } }
    }],
    series: [{
      name: '调用次数',
      type: 'bar',
      data: rows.map(r => r.calls || 0),
      barMaxWidth: 18,
      itemStyle: { color: '#8fb3d9', borderRadius: [3, 3, 0, 0] }
    }]
  }
  if (hasCost.value) {
    option.yAxis.push({
      type: 'value',
      name: 'CNY',
      nameTextStyle: { color: '#8b99ad', fontSize: 10 },
      axisLabel: { color: '#8b99ad', fontSize: 11, formatter: shortNum },
      splitLine: { show: false }
    })
    option.series.push({
      name: '成本',
      type: 'line',
      yAxisIndex: 1,
      data: rows.map(r => r.costCNY),
      connectNulls: false,
      symbol: 'circle',
      symbolSize: 4,
      lineStyle: { width: 2, color: '#E08A1E' },
      itemStyle: { color: '#E08A1E' }
    })
  }
  return option
}

function purposeOption() {
  const rows = (data.value?.byPurpose || []).filter(p => p.tokens != null && p.tokens > 0)
  return {
    color: ['#2C75B8', '#4FA37A', '#E08A1E', '#8E6BB8', '#D64541', '#3AA6B9'],
    tooltip: {
      trigger: 'item',
      formatter: p => `${p.name}<br/>Token：${fmtNum(p.value)}（${p.percent}%）`
    },
    legend: {
      bottom: 0,
      icon: 'circle',
      itemWidth: 8,
      itemHeight: 8,
      textStyle: { fontSize: 11, color: '#6d7d92' }
    },
    series: [{
      type: 'pie',
      radius: ['42%', '66%'],
      center: ['50%', '45%'],
      avoidLabelOverlap: true,
      itemStyle: { borderColor: '#fff', borderWidth: 2, borderRadius: 6 },
      label: { formatter: '{b}\n{d}%', fontSize: 11, color: '#4a5a70' },
      labelLine: { length: 8, length2: 8 },
      data: rows.map(p => ({ name: p.label, value: p.tokens }))
    }]
  }
}

function userOption() {
  const rows = userRows.value.filter(u => u.tokens != null && u.tokens > 0)
  return {
    grid: { left: 84, right: 52, top: 10, bottom: 24 },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (ps) => {
        const row = rows[ps[0].dataIndex]
        return `${userName(row.userId)}<br/>Token：${fmtNum(row.tokens)}<br/>调用：${fmtNum(row.calls)} 次`
      }
    },
    xAxis: {
      type: 'value',
      axisLabel: { color: '#8b99ad', fontSize: 11, formatter: shortNum },
      splitLine: { lineStyle: { color: '#eef1f6' } }
    },
    yAxis: {
      type: 'category',
      inverse: true,
      data: rows.map(u => userName(u.userId)),
      axisLabel: { color: '#4a5a70', fontSize: 11 }
    },
    series: [{
      type: 'bar',
      data: rows.map(u => u.tokens),
      barMaxWidth: 16,
      itemStyle: { color: '#2C75B8', borderRadius: [0, 4, 4, 0] },
      label: {
        show: true,
        position: 'right',
        formatter: p => shortNum(p.value),
        fontSize: 10,
        color: '#6d7d92'
      }
    }]
  }
}

function csvCell(v) {
  const s = v == null ? '' : String(v)
  return /[",\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
}

function successText(s) {
  if (s === 1) return '成功'
  if (s === 0) return '失败'
  return '未记录'
}

function exportCsv() {
  if (!details.value.length) return
  const header = ['时间', '用户', '用户ID', 'purpose', '用途', '模型',
    '输入token', '输出token', '合计token', '时延(ms)', '成功状态']
  const lines = [header.join(',')]
  for (const r of details.value) {
    lines.push([
      fmtTime(r.createdAt),
      userName(r.userId),
      r.userId,
      r.purpose,
      purposeLabel(r.purpose),
      r.model,
      r.promptTokens,
      r.completionTokens,
      r.totalTokens,
      r.latencyMs,
      successText(r.success)
    ].map(csvCell).join(','))
  }
  const blob = new Blob([`\uFEFF${lines.join('\r\n')}`], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  const [from, to] = dateRange.value
  a.href = url
  a.download = `llm-usage_${from}_${to}.csv`
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}

onMounted(async () => {
  initCharts()
  await load()
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', resizeCharts)
  tokenChart?.dispose()
  callChart?.dispose()
  purposeChart?.dispose()
  userChart?.dispose()
})
</script>

<style scoped>
.usage { max-width: 1320px; }
.head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.head-text { min-width: 280px; }
.pt { font-size: 20px; font-weight: 650; margin: 0 0 4px; color: #142033; }
.pdesc { color: #6d7d92; font-size: 12.5px; line-height: 1.6; margin: 0 0 16px; }
.filters { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.date { width: 250px; }
.user-select { width: 140px; }

.kpis { display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 12px; margin-bottom: 14px; }
.kpi { border: 1px solid #e6ebf2; border-radius: 12px; }
.kpi :deep(.el-card__body) { padding: 14px 16px; }
.kpi-l { font-size: 12px; color: #7b8aa0; margin-bottom: 8px; }
.kpi-v { font-size: 23px; font-weight: 800; color: #0A1B33; line-height: 1.2; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.kpi-v small { font-size: 11px; font-weight: 500; color: #8b99ad; margin-left: 4px; }
.kpi-v.muted { color: #b4bfcc; }
.kpi-sub { margin-top: 6px; font-size: 11px; color: #8b99ad; line-height: 1.4; min-height: 16px; }

.row { margin-bottom: 14px; }
.chart-card { height: 100%; }
.card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-weight: 600; color: #142033; }
.tip { font-size: 11px; color: #8b99ad; font-weight: 400; }
.chart-wrap { position: relative; }
.chart { height: 260px; width: 100%; }
.user-chart { height: 210px; }
.chart-empty { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center;
  background: rgba(255, 255, 255, .72); color: #8b99ad; font-size: 13px; }

.ulist { margin-top: 4px; padding-top: 10px; border-top: 1px solid #eef1f6; }
.urow { display: flex; align-items: center; gap: 8px; padding: 3px 0; font-size: 12px; }
.uname { width: 62px; flex: none; color: #3e4e63; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.ubar { flex: 1; height: 6px; border-radius: 3px; background: #eef1f6; overflow: hidden; }
.ubar i { display: block; height: 100%; border-radius: 3px; background: linear-gradient(90deg, #2C75B8, #7eb0ea); }
.uval { width: 70px; text-align: right; color: #142033; font-variant-numeric: tabular-nums; }
.upct { width: 44px; text-align: right; color: #8b99ad; font-variant-numeric: tabular-nums; }
.unote { margin-top: 8px; font-size: 11px; color: #9aa7b8; line-height: 1.5; }

.detail-card :deep(.el-card__body) { padding-top: 8px; }
.detail-table { width: 100%; }
.detail-table .muted { color: #b4bfcc; }
.pager { display: flex; justify-content: flex-end; margin-top: 10px; }

@media (max-width: 1200px) {
  .kpis { grid-template-columns: repeat(3, minmax(0, 1fr)); }
}
@media (max-width: 760px) {
  .kpis { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .date { width: 220px; }
}
</style>
