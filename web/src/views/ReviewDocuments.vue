<template>
  <div>
    <h2 class="pt">{{ stage === 'formal' ? '正式单据' : '过程单据' }}</h2>
    <p class="pdesc">{{ stage === 'formal'
      ? '已归档的业务单据，保留单据编号、创建日期、名称、审核文本和审核文件。'
      : '办理和预审过程中的单据。预审会自动生成过程单据，确认后可转为正式单据。' }}</p>
    <div style="margin-bottom: 14px">
      <el-button type="primary" @click="openCreate">＋ 新建单据</el-button>
      <el-button v-if="stage === 'process'" @click="router.push('/precheck')">发起预审</el-button>
    </div>
    <el-card shadow="never">
      <el-table :data="rows" stripe @row-click="openDetail">
        <el-table-column prop="id" label="单据 ID" width="90" />
        <el-table-column label="创建日期" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="name" label="单据名称" min-width="180" />
        <el-table-column label="场景" width="110">
          <template #default="{ row }">{{ scenarioLabel(row.scenario) }}</template>
        </el-table-column>
        <el-table-column prop="externalNo" label="编号" min-width="150" />
        <el-table-column label="审核文件" width="100">
          <template #default="{ row }">{{ row.fileCount || 0 }}</template>
        </el-table-column>
        <el-table-column label="最近结论" width="140">
          <template #default="{ row }">
            <span v-if="!row.latestResult">—</span>
            <el-tag v-else :type="resultType(row.latestResult)" size="small">
              {{ typeLabel(row.latestType) }} · {{ resultLabel(row.latestResult) }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dlg" title="新建单据" width="520px">
      <el-form label-width="80px">
        <el-form-item label="单据名称"><el-input v-model="form.name" maxlength="255" /></el-form-item>
        <el-form-item label="场景">
          <el-select v-model="form.scenario" clearable placeholder="可不选" style="width: 100%">
            <el-option label="资产处置" value="asset" />
            <el-option label="对外担保" value="guarantee" />
            <el-option label="资产租赁" value="lease" />
          </el-select>
        </el-form-item>
        <el-form-item label="审核文本"><el-input v-model="form.reviewText" type="textarea" :rows="5" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dlg = false">取消</el-button>
        <el-button type="primary" @click="create">保存</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="drawer" :title="detail.name || '单据'" size="560px">
      <template v-if="detail.id">
        <el-form label-width="80px">
          <el-form-item label="单据 ID"><span>{{ detail.id }}</span></el-form-item>
          <el-form-item label="编号"><span>{{ detail.externalNo }}</span></el-form-item>
          <el-form-item label="创建日期"><span>{{ formatTime(detail.createdAt) }}</span></el-form-item>
          <el-form-item label="单据名称"><el-input v-model="detail.name" /></el-form-item>
          <el-form-item label="审核文本">
            <el-input v-model="detail.reviewText" type="textarea" :rows="6" />
          </el-form-item>
        </el-form>
        <el-button type="primary" @click="saveText">保存文本</el-button>
        <el-button v-if="stage === 'process'" @click="promote">转为正式单据</el-button>
        <div v-if="detail.scenarios?.length" class="basis">
          <div v-for="item in detail.scenarios" :key="item.id">
            审核场景 {{ item.name }}：知识库 {{ (item.libraryNames || []).join('、') || '未配置' }}；规则 {{ ruleNames(item) }}
          </div>
        </div>

        <h3 class="sub">审核文件</h3>
        <el-upload :show-file-list="false" :http-request="upload">
          <el-button>上传审核文件</el-button>
        </el-upload>
        <el-table :data="detail.files || []" size="small" style="margin-top: 10px">
          <el-table-column prop="fileName" label="文件名" min-width="180" />
          <el-table-column label="大小" width="90">
            <template #default="{ row }">{{ sizeLabel(row.sizeBytes) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="140">
            <template #default="{ row }">
              <el-button link type="primary" @click="download(row)">下载</el-button>
              <el-button link @click="removeFile(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>

        <h3 class="sub">本单审核记录</h3>
        <el-table :data="detail.records || []" size="small">
          <el-table-column label="时间" width="160">
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="类型" width="100">
            <template #default="{ row }">{{ typeLabel(row.reviewType) }}</template>
          </el-table-column>
          <el-table-column label="结论" width="80">
            <template #default="{ row }">{{ resultLabel(row.result) }}</template>
          </el-table-column>
          <el-table-column label="摘要" min-width="160">
            <template #default="{ row }">{{ briefSummary(row.summary) }}</template>
          </el-table-column>
        </el-table>

        <h3 class="sub">登记一次审核</h3>
        <el-form label-width="80px">
          <el-form-item label="结论">
            <el-radio-group v-model="manual.result">
              <el-radio value="PASS">通过</el-radio>
              <el-radio value="YELLOW">黄</el-radio>
              <el-radio value="RED">红</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="说明"><el-input v-model="manual.summary" type="textarea" :rows="3" /></el-form-item>
        </el-form>
        <el-button @click="addManual">登记</el-button>
      </template>
    </el-drawer>
  </div>
</template>

<script setup>
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  addReviewRecord, createReviewDocument, deleteReviewFile, downloadReviewFile,
  getReviewDocument, getReviewDocuments, promoteReviewDocument, updateReviewDocument, uploadReviewFile
} from '../api'

const props = defineProps({ stage: { type: String, required: true } })
const router = useRouter()

const rows = ref([])
const dlg = ref(false)
const drawer = ref(false)
const form = ref({ name: '', scenario: '', reviewText: '' })
const detail = ref({})
const manual = ref({ result: 'PASS', summary: '' })

onMounted(load)
watch(() => props.stage, () => { drawer.value = false; load() })

async function load() {
  rows.value = await getReviewDocuments(props.stage)
}
function openCreate() {
  form.value = { name: '', scenario: '', reviewText: '' }
  dlg.value = true
}
async function create() {
  try {
    const created = await createReviewDocument({ ...form.value, stage: props.stage })
    dlg.value = false
    await load()
    await openDetail(created)
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  }
}
async function openDetail(row) {
  detail.value = await getReviewDocument(row.id)
  manual.value = { result: 'PASS', summary: '' }
  drawer.value = true
}
async function saveText() {
  try {
    detail.value = await updateReviewDocument(detail.value.id, {
      name: detail.value.name,
      reviewText: detail.value.reviewText
    })
    await load()
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  }
}
async function upload({ file }) {
  const body = new FormData()
  body.append('file', file)
  try {
    await uploadReviewFile(detail.value.id, body)
    detail.value = await getReviewDocument(detail.value.id)
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '上传失败')
  }
}
async function download(file) {
  const blob = await downloadReviewFile(detail.value.id, file.id)
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = file.fileName
  a.click()
  URL.revokeObjectURL(url)
}
async function removeFile(file) {
  await deleteReviewFile(detail.value.id, file.id)
  detail.value = await getReviewDocument(detail.value.id)
  await load()
}
async function promote() {
  try {
    await promoteReviewDocument(detail.value.id)
    drawer.value = false
    await load()
    ElMessage.success('已转为正式单据')
    router.push('/documents/formal')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '转换失败')
  }
}
async function addManual() {
  try {
    await addReviewRecord(detail.value.id, manual.value)
    detail.value = await getReviewDocument(detail.value.id)
    manual.value = { result: 'PASS', summary: '' }
    await load()
    ElMessage.success('已登记')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '登记失败')
  }
}
function formatTime(v) {
  if (!v) return ''
  return String(v).replace('T', ' ').slice(0, 19)
}
function scenarioLabel(v) {
  return { asset: '资产处置', guarantee: '对外担保', lease: '资产租赁' }[v] || '—'
}
function typeLabel(v) {
  return { precheck: '预审', stock_scan: '存量扫描', manual: '手工登记' }[v] || '—'
}
function resultLabel(v) {
  return { PASS: '通过', RED: '红', YELLOW: '黄' }[v] || v || '—'
}
function resultType(v) {
  if (v === 'RED') return 'danger'
  if (v === 'YELLOW') return 'warning'
  if (v === 'PASS') return 'success'
  return 'info'
}
function sizeLabel(n) {
  if (!n && n !== 0) return ''
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  return (n / 1024 / 1024).toFixed(1) + ' MB'
}
function ruleNames(item) {
  const names = (item.rules || []).map(rule => rule.name).filter(Boolean)
  if (!names.length) return '未添加'
  return names.length > 3 ? names.slice(0, 3).join('、') + ' 等 ' + names.length + ' 条' : names.join('、')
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
  return raw.length > 80 ? raw.slice(0, 80) + '…' : raw
}
</script>

<style scoped>
.sub { margin: 22px 0 10px; font-size: 15px; }
.basis { margin: 12px 0 0; color: #5d6d82; font-size: 13px; }
</style>
