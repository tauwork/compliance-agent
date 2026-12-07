<template>
  <div class="audit">
    <h2 class="pt">系统日志</h2>
    <p class="pdesc">哈希链只追加、不修改。这里按时间倒序展示业务事实快照，批准强制入库的原因也记录在此。</p>

    <el-card shadow="never" class="filters">
      <el-form :inline="true" class="filter-form" @submit.prevent>
        <el-form-item label="时间">
          <el-date-picker v-model="range" type="datetimerange" value-format="YYYY-MM-DD HH:mm:ss"
                          start-placeholder="开始时间" end-placeholder="结束时间" style="width: 340px" />
        </el-form-item>
        <el-form-item label="动作">
          <el-select v-model="query.action" clearable filterable allow-create placeholder="全部动作" style="width: 170px">
            <el-option v-for="a in ACTION_OPTIONS" :key="a.value" :label="a.label" :value="a.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="业务类型">
          <el-select v-model="query.bizType" clearable filterable allow-create placeholder="全部类型" style="width: 150px">
            <el-option v-for="b in BIZ_OPTIONS" :key="b.value" :label="b.label" :value="b.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="实体">
          <el-input v-model="query.entityRef" clearable placeholder="政策 ID / 文件 ID" style="width: 150px" />
        </el-form-item>
        <el-form-item label="关键字">
          <el-input v-model="query.keyword" clearable placeholder="原因、标题、政策 ID" style="width: 180px"
                    @keyup.enter="search" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="loading" @click="search">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
      <div class="toolbar">
        <span class="hint">共 {{ total }} 条记录</span>
        <div class="tool-right">
          <el-tag v-if="chain" :type="chain.valid ? 'success' : 'danger'" size="small">
            哈希链{{ chain.valid ? '校验通过' : `断点 #${chain.brokenAt}` }} · 共 {{ chain.total }} 行
          </el-tag>
          <el-button size="small" :loading="verifying" @click="verify">校验哈希链</el-button>
        </div>
      </div>
    </el-card>

    <el-table v-loading="loading" :data="rows" stripe row-key="id" empty-text="没有匹配的审计记录">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="detail">
            <div class="detail-title">事实快照</div>
            <pre class="payload">{{ pretty(row.payload) }}</pre>
            <div class="detail-title">哈希链</div>
            <div class="hash-grid">
              <span>event_id</span><code>{{ row.eventId }}</code>
              <span>prev_hash</span><code>{{ row.prevHash }}</code>
              <span>hash</span><code>{{ row.hash }}</code>
            </div>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="id" label="#" width="76" />
      <el-table-column label="时间" width="168">
        <template #default="{ row }">{{ formatTime(row.ts) }}</template>
      </el-table-column>
      <el-table-column label="业务类型" width="118">
        <template #default="{ row }">
          <el-tag size="small" type="info">{{ bizLabel(row.bizType) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="动作" width="148">
        <template #default="{ row }">
          <el-tag size="small" :type="actionType(row.action)">{{ actionLabel(row.action) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="实体" width="120">
        <template #default="{ row }">
          <el-button v-if="policyIdOf(row)" link type="primary" title="打开政策"
                     @click="$router.push(`/policies/${policyIdOf(row)}`)">
            {{ entityLabel(row) }}
          </el-button>
          <span v-else>{{ row.entityRef || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="摘要" min-width="260" show-overflow-tooltip>
        <template #default="{ row }">{{ summary(row) }}</template>
      </el-table-column>
      <el-table-column label="哈希" width="132">
        <template #default="{ row }">
          <code class="mono" :title="row.hash">{{ shortHash(row.hash) }}</code>
        </template>
      </el-table-column>
    </el-table>

    <div class="pager">
      <el-pagination v-model:current-page="page" v-model:page-size="size"
                     :total="total" :page-sizes="[20, 50, 100]"
                     layout="total, sizes, prev, pager, next"
                     @current-change="load" @size-change="onSizeChange" />
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getAuditLogs, verifyChain } from '../api'

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(false)
const verifying = ref(false)
const chain = ref(null)
const range = ref(null)
const query = reactive({ action: '', bizType: '', entityRef: '', keyword: '' })

const ACTION_LABEL = {
  DEDUP_OVERRIDE: '去重强制入库',
  DEDUP_BLOCKED: '去重拦截',
  CONFIRM: '摄取确认',
  INGEST: '摄取解析',
  TEXT_CORRECT: '正文校对',
  REPARSE: '重新解析',
  ABANDON: '放弃草稿',
  FAILED: '解析失败',
  UNSUPPORTED: '暂不支持',
  OCR_START: 'OCR 开始',
  OCR_DONE: 'OCR 完成',
  OCR_FAILED: 'OCR 失败',
  OCR_REQUEUE: 'OCR 重新排队',
  decompose: '政策拆解',
  approve: '审批',
  analyze: '智能分析',
  precheck: '前置预审',
  submit: '提交',
  scan: '巡检',
  create: '创建',
  assign: '分派',
  execute: '执行',
  resolve: '处理',
  verify: '复核',
  close: '关闭',
  'status:closed': '状态关闭'
}
const BIZ_LABEL = {
  POLICY: '政策',
  POLICY_INGEST: '政策摄取',
  POLICY_DECOMPOSE: '政策拆解',
  DECL_SUBMIT: '申报提交',
  DECL_PRECHECK: '前置预审',
  RISK_EVENT: '风险事件',
  TICKET: '整改工单',
  INSPECTION: '全量巡检',
  AGENT_ANALYZE: '智能分析'
}
const ACTION_OPTIONS = Object.entries(ACTION_LABEL).map(([value, label]) => ({ value, label }))
const BIZ_OPTIONS = Object.entries(BIZ_LABEL).map(([value, label]) => ({ value, label }))

onMounted(load)

async function load() {
  loading.value = true
  try {
    const params = { page: page.value, size: size.value }
    if (query.action) params.action = query.action
    if (query.bizType) params.bizType = query.bizType
    if (query.entityRef.trim()) params.entityRef = query.entityRef.trim()
    if (query.keyword.trim()) params.keyword = query.keyword.trim()
    if (range.value?.length === 2) {
      params.from = range.value[0]
      params.to = range.value[1]
    }
    const data = await getAuditLogs(params)
    rows.value = data.items || []
    total.value = data.total || 0
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '审计日志加载失败')
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 1
  load()
}

function reset() {
  query.action = ''
  query.bizType = ''
  query.entityRef = ''
  query.keyword = ''
  range.value = null
  page.value = 1
  load()
}

function onSizeChange() {
  page.value = 1
  load()
}

async function verify() {
  verifying.value = true
  try {
    chain.value = await verifyChain()
    if (chain.value.valid) ElMessage.success(`哈希链校验通过，共 ${chain.value.total} 行`)
    else ElMessage.error(`哈希链在第 ${chain.value.brokenAt} 行断裂`)
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '哈希链校验失败')
  } finally {
    verifying.value = false
  }
}

function actionLabel(action) {
  return ACTION_LABEL[action] || action || '—'
}
function bizLabel(bizType) {
  return BIZ_LABEL[bizType] || bizType || '—'
}
function actionType(action) {
  if (action === 'DEDUP_OVERRIDE') return 'warning'
  if (action === 'FAILED' || action === 'UNSUPPORTED' || action === 'OCR_FAILED') return 'danger'
  if (action === 'CONFIRM' || action === 'INGEST') return 'success'
  return 'info'
}

// 文件确认入库的强制记录 entityRef 是 fileId，真实政策 ID 在 payload 里
function policyIdOf(row) {
  const p = row?.payload
  if (p && typeof p === 'object' && p.policyId != null) return p.policyId
  if (row?.bizType === 'POLICY' && /^\d+$/.test(String(row.entityRef || ''))) return row.entityRef
  return null
}
function entityLabel(row) {
  const pid = policyIdOf(row)
  return pid ? `政策 ${pid}` : (row.entityRef || '—')
}

function summary(row) {
  const p = row.payload
  if (p && typeof p === 'object') {
    if (p.reason) return `原因：${p.reason}`
    if (p.title) return p.title
    if (p.policyId != null) return `政策 ${p.policyId}`
    return JSON.stringify(p)
  }
  return String(p ?? '')
}

function pretty(payload) {
  if (payload == null) return '{}'
  if (typeof payload === 'string') return payload
  return JSON.stringify(payload, null, 2)
}
function formatTime(v) {
  if (!v) return '—'
  return String(v).replace('T', ' ').slice(0, 19)
}
function shortHash(v) {
  if (!v) return '—'
  return v.length > 16 ? `${v.slice(0, 16)}…` : v
}
</script>

<style scoped>
.filters { margin-bottom: 12px; }
.filter-form { row-gap: 4px; }
.filter-form :deep(.el-form-item) { margin-bottom: 10px; }
.toolbar { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.tool-right { display: flex; align-items: center; gap: 10px; }
.hint { color: #7b8aa0; font-size: 12.5px; }
.detail { padding: 6px 12px 12px; }
.detail-title { font-size: 12px; color: #7b8aa0; margin: 10px 0 6px; }
.payload { margin: 0; padding: 10px 12px; background: #fafbfd; border: 1px solid #eef1f6;
  border-radius: 6px; max-height: 280px; overflow: auto; font-size: 12.5px; line-height: 1.7;
  white-space: pre-wrap; word-break: break-all; color: #2b3547; }
.hash-grid { display: grid; grid-template-columns: 90px 1fr; gap: 6px 10px; font-size: 12px; color: #3d4d63; }
.hash-grid span { color: #7b8aa0; }
.hash-grid code, .mono { font-family: Consolas, "Courier New", monospace; font-size: 12px; }
.pager { display: flex; justify-content: flex-end; margin-top: 14px; }
</style>
