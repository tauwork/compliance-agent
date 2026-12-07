<template>
  <div class="wrap">
    <aside class="libs">
      <div class="lib-actions">
        <el-button size="small" @click="catDlg = true">新建分类</el-button>
        <el-button size="small" type="primary" @click="openLibrary">新建单据库</el-button>
      </div>
      <div v-for="c in tree" :key="c.id" class="cat">
        <div class="cat-name">
          <span>{{ c.name }}</span>
          <span class="cat-ops">
            <el-button link size="small" @click="openRename(c)">修改</el-button>
            <el-button link size="small" type="danger" @click="removeCategory(c)">删除</el-button>
          </span>
        </div>
        <div v-for="lib in c.libraries" :key="lib.id" class="lib" :class="{ on: libraryId === lib.id }"
             @click="pick(c, lib)">
          <span>{{ lib.name }}</span>
          <em>{{ lib.documentCount }}</em>
        </div>
      </div>
    </aside>
    <div class="main">
    <h2 class="pt">{{ stage === 'formal' ? '正式单据' : '过程单据' }}</h2>
    <p class="pdesc">{{ currentLabel }}。{{ stage === 'formal'
      ? '已归档的业务单据，保留单据编号、创建日期、名称、审核文本和审核文件。'
      : '办理和预审过程中的单据。预审会自动归入对应单据库，确认后可转为正式单据。' }}</p>
    <div style="margin-bottom: 14px">
      <el-button type="primary" @click="openCreate">＋ 新建单据</el-button>
      <el-button v-if="stage === 'process'" @click="router.push('/assistant')">发起预审</el-button>
    </div>
    <el-card shadow="never">
      <el-table :data="shown" stripe empty-text="这个单据库下没有单据" @row-click="openDetail">
        <el-table-column prop="id" label="单据 ID" width="90" />
        <el-table-column label="创建日期" width="170">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="name" label="单据名称" min-width="180" />
        <el-table-column prop="libraryName" label="单据库" width="120" />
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
        <el-form-item label="单据库"><el-input :model-value="libraryName" disabled /></el-form-item>
        <el-form-item label="单据名称"><el-input v-model="form.name" maxlength="255" /></el-form-item>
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
        <el-button type="primary" plain :loading="auditing" @click="runAudit">按场景审核</el-button>
        <p v-if="auditNote" class="hint">{{ auditNote }}</p>
        <div v-for="item in auditResult" :key="item.recordId" class="audit-card">
          <b>{{ item.scenarioName || '审核' }} · {{ resultLabel(item.result) }}</b>
          <div v-for="(h, i) in item.hits || []" :key="i" class="hint">
            <template v-if="h.status === 'hit'">{{ h.code }} {{ h.name }}：{{ h.advice }}<span v-if="h.clauseRef"> 依据：{{ h.clauseRef }}</span></template>
            <template v-else>{{ h.advice }}</template>
          </div>
        </div>
        <el-button v-if="stage === 'process'" @click="promote">转为正式单据</el-button>
        <div v-if="detail.scenarios?.length" class="basis">
          <div v-for="item in detail.scenarios" :key="item.id">
            审核场景 {{ item.name }}：单据库 {{ joinNames(item.documentLibraryNames) }}；知识库 {{ joinNames(item.libraryNames) }}；规则集 {{ joinNames(item.ruleSetNames) }}；本体库 {{ joinNames(item.ontologyLibraryNames) }}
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
          <el-table-column label="结论" width="140">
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
              <el-radio value="PASS">绿</el-radio>
              <el-radio value="YELLOW">黄</el-radio>
              <el-radio value="RED">红</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="说明"><el-input v-model="manual.summary" type="textarea" :rows="3" /></el-form-item>
        </el-form>
        <el-button @click="addManual">登记</el-button>
      </template>
    </el-drawer>

    <el-dialog v-model="catDlg" title="新建分类" width="420px">
      <el-input v-model="catName" placeholder="例如：租赁业务" />
      <template #footer>
        <el-button @click="catDlg = false">取消</el-button>
        <el-button type="primary" @click="addCategory">创建</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="renameDlg" title="修改分类" width="420px">
      <el-input v-model="renameName" placeholder="分类名称" />
      <template #footer>
        <el-button @click="renameDlg = false">取消</el-button>
        <el-button type="primary" @click="saveRename">保存</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="libDlg" title="新建单据库" width="460px">
      <el-form label-width="80px">
        <el-form-item label="所属分类">
          <el-select v-model="libForm.categoryId" style="width: 100%">
            <el-option v-for="c in tree" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="libForm.name" /></el-form-item>
        <el-form-item label="说明"><el-input v-model="libForm.description" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="libDlg = false">取消</el-button>
        <el-button type="primary" @click="addLibrary">创建</el-button>
      </template>
    </el-dialog>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  addReviewRecord, auditReviewDocument, createDocumentCategory, createDocumentLibrary, createReviewDocument, deleteDocumentCategory,
  deleteReviewFile, downloadReviewFile, getDocumentTree, getReviewDocument, getReviewDocuments,
  promoteReviewDocument, renameDocumentCategory, updateReviewDocument, uploadReviewFile
} from '../api'

const props = defineProps({ stage: { type: String, required: true } })
const router = useRouter()

const rows = ref([])
const tree = ref([])
const libraryId = ref(null)
const categoryName = ref('')
const libraryName = ref('')
const dlg = ref(false)
const drawer = ref(false)
const catDlg = ref(false)
const renameDlg = ref(false)
const libDlg = ref(false)
const catName = ref('')
const renameId = ref(null)
const renameName = ref('')
const libForm = ref({ categoryId: null, name: '', description: '' })
const form = ref({ name: '', reviewText: '' })
const detail = ref({})
const auditing = ref(false)
const auditResult = ref([])
const auditNote = ref('')
const manual = ref({ result: 'PASS', summary: '' })

const currentLabel = computed(() => `${categoryName.value || '分类'} / ${libraryName.value || '单据库'}`)
const shown = computed(() => rows.value.filter(row => row.libraryId === libraryId.value))

onMounted(load)
watch(() => props.stage, () => { drawer.value = false; load() })

async function load() {
  const [nextTree, nextRows] = await Promise.all([getDocumentTree(props.stage), getReviewDocuments(props.stage)])
  tree.value = nextTree
  rows.value = nextRows
  const flat = tree.value.flatMap(c => (c.libraries || []).map(lib => ({ c, lib })))
  const current = flat.find(x => x.lib.id === libraryId.value)
  if (current) pick(current.c, current.lib)
  else if (flat[0]) pick(flat[0].c, flat[0].lib)
}
function pick(category, lib) {
  libraryId.value = lib.id
  categoryName.value = category.name
  libraryName.value = lib.name
  libForm.value.categoryId = category.id
}
function openCreate() {
  if (!libraryId.value) {
    ElMessage.warning('先选择一个单据库')
    return
  }
  form.value = { name: '', reviewText: '' }
  dlg.value = true
}
async function create() {
  try {
    const created = await createReviewDocument({ ...form.value, stage: props.stage, libraryId: libraryId.value })
    dlg.value = false
    await load()
    await openDetail(created)
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  }
}
async function openDetail(row) {
  auditResult.value = []
  auditNote.value = ''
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
function joinNames(list) {
  return (list || []).join('、') || '未配置'
}
function openLibrary() {
  if (!libForm.value.categoryId && tree.value[0]) libForm.value.categoryId = tree.value[0].id
  libDlg.value = true
}
function openRename(category) {
  renameId.value = category.id
  renameName.value = category.name
  renameDlg.value = true
}
async function addCategory() {
  if (!catName.value.trim()) return
  await createDocumentCategory(catName.value.trim())
  catName.value = ''
  catDlg.value = false
  await load()
}
async function saveRename() {
  if (!renameName.value.trim()) {
    ElMessage.warning('填写分类名称')
    return
  }
  try {
    await renameDocumentCategory(renameId.value, renameName.value.trim())
    renameDlg.value = false
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '修改失败')
  }
}
async function removeCategory(category) {
  const libs = category.libraries || []
  const count = libs.reduce((n, lib) => n + (lib.documentCount || 0), 0)
  const detailText = libs.length
    ? `分类「${category.name}」下的 ${libs.length} 个单据库会一起删除。${count ? `其中 ${count} 条单据改放到「未归集」。` : ''}`
    : `删除分类「${category.name}」。`
  try {
    await ElMessageBox.confirm(detailText, '删除分类', { type: 'warning', confirmButtonText: '删除' })
  } catch { return }
  await deleteDocumentCategory(category.id)
  await load()
}
async function addLibrary() {
  if (!libForm.value.name.trim() || !libForm.value.categoryId) {
    ElMessage.warning('选择分类并填写单据库名称')
    return
  }
  const created = await createDocumentLibrary({ ...libForm.value, name: libForm.value.name.trim() })
  libDlg.value = false
  libForm.value = { ...libForm.value, name: '', description: '' }
  await load()
  const category = tree.value.find(c => c.id === created.categoryId)
  const lib = category?.libraries.find(item => item.id === created.id)
  if (category && lib) pick(category, lib)
}
async function runAudit() {
  auditing.value = true
  auditNote.value = '附件未纳入本次判定。'
  try {
    auditResult.value = await auditReviewDocument(detail.value.id)
    detail.value = await getReviewDocument(detail.value.id)
    await load()
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '审核失败')
  } finally {
    auditing.value = false
  }
}
function typeLabel(v) {
  return { precheck: '预审', stock_scan: '存量扫描', manual: '手工登记', document: '单据审核' }[v] || '—'
}
function resultLabel(v) {
  return { PASS: '绿', RED: '红', YELLOW: '黄', UNDETERMINED: '无法判定', UNCONFIGURED: '未配置可执行规则' }[v] || v || '—'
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
.wrap { display: flex; gap: 14px; align-items: flex-start; }
.libs { width: 220px; flex: none; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 12px; }
.lib-actions { display: flex; gap: 8px; margin-bottom: 12px; }
.cat { margin-bottom: 12px; }
.cat-name { display: flex; align-items: center; justify-content: space-between; gap: 4px; font-size: 12px; color: #8b99ad; margin-bottom: 6px; }
.cat-name > span:first-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cat-ops { display: flex; flex: none; }
.cat-ops .el-button { margin-left: 0; padding: 0 2px; height: auto; }
.lib { display: flex; justify-content: space-between; padding: 8px 10px; border-radius: 6px; cursor: pointer; font-size: 13px; }
.lib:hover { background: #f2f6fb; }
.lib.on { background: #eaf2fc; color: #1e4e8c; font-weight: 700; }
.lib em { font-style: normal; color: #8b99ad; }
.main { flex: 1; min-width: 0; }
.sub { margin: 22px 0 10px; font-size: 15px; }
.basis { margin: 12px 0 0; color: #5d6d82; font-size: 13px; line-height: 1.6; }
.audit-card { margin-top: 10px; padding: 10px 12px; background: #f7f9fc; border-radius: 8px; font-size: 13px; line-height: 1.6; }
</style>
