<template>
  <div>
    <h2 class="pt">审核记录</h2>
    <p class="pdesc">每一次审核单独留痕。前置预审写入「预审」，全量巡检写入「存量扫描」。</p>
    <el-radio-group v-model="type" style="margin-bottom: 14px" @change="load">
      <el-radio-button value="all">全部</el-radio-button>
      <el-radio-button value="precheck">预审</el-radio-button>
      <el-radio-button value="stock_scan">存量扫描</el-radio-button>
      <el-radio-button value="manual">手工登记</el-radio-button>
    </el-radio-group>
    <el-card shadow="never">
      <el-table :data="rows" stripe @row-click="openRecord" :row-class-name="() => 'clickable'">
        <el-table-column prop="id" label="记录 ID" width="90" />
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ typeLabel(row.reviewType) }}</template>
        </el-table-column>
        <el-table-column prop="documentName" label="单据名称" min-width="160" />
        <el-table-column prop="externalNo" label="单据编号" min-width="150" />
        <el-table-column label="结论" width="90">
          <template #default="{ row }">
            <el-tag :type="resultType(row.result)" size="small">{{ resultLabel(row.result) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="摘要" min-width="220">
          <template #default="{ row }">{{ briefSummary(row.summary) }}</template>
        </el-table-column>
      </el-table>
    </el-card>
    <el-dialog v-model="dvVisible" :title="dvTitle" width="860px" top="6vh">
      <div v-if="dvLoading" class="pdesc">读取判定视图…</div>
      <DecisionView v-else-if="dvView" :view="dvView" />
      <div v-else class="pdesc">这条记录没有存档判定视图（视图上线前的旧记录，或该场景不产生判定视图）。</div>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { getReviewRecords, getRecordDecisionView } from '../api'
import DecisionView from '../components/DecisionView.vue'

const type = ref('all')
const rows = ref([])
const dvVisible = ref(false)
const dvLoading = ref(false)
const dvView = ref(null)
const dvTitle = ref('判定视图')

onMounted(load)

async function load() {
  rows.value = await getReviewRecords(type.value)
}

async function openRecord(row) {
  dvTitle.value = `判定视图 · ${row.documentName || row.externalNo || '记录 ' + row.id}`
  dvVisible.value = true
  dvView.value = null
  dvLoading.value = true
  try {
    dvView.value = await getRecordDecisionView(row.id)
  } catch (e) {
    dvView.value = null
  } finally {
    dvLoading.value = false
  }
}
function formatTime(v) {
  if (!v) return ''
  return String(v).replace('T', ' ').slice(0, 19)
}
function typeLabel(v) {
  return { precheck: '预审', stock_scan: '存量扫描', manual: '手工登记', document: '单据审核' }[v] || v || '—'
}
function resultLabel(v) {
  return { PASS: '绿', RED: '红', YELLOW: '黄灯 · 需人工复核', UNDETERMINED: '黄灯 · 需人工复核', UNCONFIGURED: '未配置可执行规则' }[v] || v || '—'
}
function resultType(v) {
  if (v === 'RED') return 'danger'
  if (v === 'YELLOW' || v === 'UNDETERMINED') return 'warning'
  if (v === 'PASS') return 'success'
  return 'info'
}
function briefSummary(text) {
  if (!text) return '—'
  const raw = String(text).trim()
  if (raw.startsWith('[')) {
    try {
      const arr = JSON.parse(raw)
      if (Array.isArray(arr)) {
        if (!arr.length) return '未命中规则'
        const names = arr.map(h => h.name || h.code).filter(Boolean).slice(0, 3)
        return '命中 ' + arr.length + ' 条' + (names.length ? '：' + names.join('、') : '')
      }
    } catch (e) { /* 保留原文 */ }
  }
  return raw.length > 120 ? raw.slice(0, 120) + '…' : raw
}
</script>

<style scoped>
:deep(.clickable) { cursor: pointer; }
</style>
