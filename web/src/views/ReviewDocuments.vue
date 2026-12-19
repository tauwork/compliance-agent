<template>
  <div class="wrap">
    <aside class="libs">
      <div class="lib-actions">
        <el-button size="small" @click="catDlg = true">新建分类</el-button>
      </div>
      <div v-for="c in tree" :key="c.id" class="cat">
        <div class="cat-name">
          <span>{{ c.name }}</span>
          <span v-if="!c.builtin" class="cat-ops">
            <el-button link size="small" @click="openRename(c)">修改</el-button>
            <el-button link size="small" type="danger" @click="removeCategory(c)">删除</el-button>
          </span>
        </div>
        <template v-for="lib in c.libraries" :key="lib.id">
          <!-- 租赁分组标题只做分组，不可点击；叶子才是单据库 -->
          <div v-if="isLeaseGroupStart(c, lib)" class="grp-name">资产租赁</div>
          <div class="lib" :class="{ on: libraryId === lib.id, child: isLeaseLib(lib) }" @click="pick(c, lib)">
            <span class="lib-name">{{ lib.name }}</span>
            <el-tag v-if="lib.leaseSegment" size="small" type="info">{{ segmentLabel(lib.leaseSegment) }}</el-tag>
            <span class="lib-side">
              <em>{{ lib.documentCount }}</em>
            </span>
          </div>
        </template>
      </div>
    </aside>
    <div class="main">
    <h2 class="pt">正式单据</h2>
    <p class="pdesc">{{ currentLabel }}。正式单据目前只有资产租赁。上传合同后自动回填表单，并生成审核契约。</p>
    <div style="margin-bottom: 14px">
      <el-button type="primary" @click="openCreate">＋ 新建单据</el-button>
    </div>
    <el-card shadow="never">
      <el-table :data="shown" stripe empty-text="这个单据类型下没有单据">
        <el-table-column prop="id" label="单据ID" width="80" />
        <el-table-column label="创建日期" width="108">
          <template #default="{ row }">
            <div class="when">
              <span>{{ dateOf(row.createdAt) }}</span>
              <span>{{ timeOf(row.createdAt) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="name" label="单据名称" min-width="180" />
        <el-table-column prop="libraryName" label="单据类型" width="100" />
        <el-table-column label="单据来源" width="96">
          <template #default="{ row }">{{ originLabel(row.origin) }}</template>
        </el-table-column>
        <el-table-column prop="externalNo" label="业务编号" min-width="160" />
        <el-table-column label="最新结论" min-width="160">
          <template #default="{ row }">
            <span v-if="!row.latestResult">—</span>
            <el-tag v-else :type="resultType(row.latestResult)" size="small">
              {{ typeLabel(row.latestType) }} · {{ resultLabel(row.latestResult) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="功能区" width="210" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openAction(row, 'view')">查看</el-button>
            <el-button link type="primary" @click="openAction(row, 'edit')">修改</el-button>
            <el-button link type="primary" @click="openAction(row, 'audit')">审核</el-button>
            <el-button link type="danger" @click="removeDocument(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dlg" title="新建单据" width="520px">
      <el-form label-width="80px">
        <el-form-item label="单据类型"><el-input :model-value="libraryName" disabled /></el-form-item>
        <el-form-item label="单据名称"><el-input v-model="form.name" maxlength="255" /></el-form-item>
        <el-form-item label="审核文本"><el-input v-model="form.reviewText" type="textarea" :rows="5" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dlg = false">取消</el-button>
        <el-button type="primary" @click="create">保存</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="drawer" :title="drawerTitle" size="920px">
      <template v-if="detail.id && mode === 'audit'">
        <div class="audit-head">
          <el-button type="primary" :loading="auditing" @click="runAudit">立即审核</el-button>
        </div>
        <ol v-if="auditSteps.length" class="audit-steps" aria-live="polite">
          <li v-for="step in auditSteps" :key="step.key" :class="step.state">
            <i />
            <div>
              <span>{{ step.label }}</span>
              <em v-if="step.detail">{{ step.detail }}</em>
            </div>
          </li>
        </ol>
        <p v-if="scenarioMissing" class="hint">当前单据还没有审核场景。请先到<router-link to="/reviews/scenarios">审核场景</router-link>配置后再审核。</p>
        <p v-if="rulesMissing" class="hint">「{{ rulesMissingName }}」规则集还没有已发布的可执行规则，这次不能给出红、黄、绿。请先到<router-link to="/rules">规则集</router-link>发布规则后再审核。</p>
        <div v-for="item in leaseAuditResult" :key="item.recordId" class="audit-card">
          <b>{{ item.scenarioName || '审核' }} · {{ resultLabel(item.result) }}</b>
          <DecisionView v-if="item.decisionView" :view="item.decisionView" />
          <template v-else>
            <p v-if="!(item.hits || []).some(h => h.status === 'hit')" class="basis">
              已对照已发布规则。解释使用规则上挂接的条款原文，没有再调用模型检索知识库。
            </p>
            <div v-for="(h, i) in item.hits || []" :key="i" class="basis">
              <template v-if="h.status === 'hit'">
                <div>{{ h.code }} {{ h.name }}</div>
                <div>{{ h.advice }}</div>
                <div>依据：{{ h.clauseRef || '依据未挂接' }}</div>
                <div v-if="h.quote">原文：{{ h.quote }}</div>
                <div v-else>没有挂接条款原文，按黄灯待人工复核。</div>
                <div v-if="h.severity !== '红' && h.checkHint">核查内容：{{ h.checkHint }}</div>
              </template>
              <div v-else>{{ h.advice }}</div>
            </div>
          </template>
        </div>
        <el-tabs v-model="auditTab" class="audit-tabs">
          <el-tab-pane label="审核契约" name="contract">
            <LeaseDocumentForm
              mode="audit"
              :form="leaseForm"
              :contract="detail.auditContract"
            />
          </el-tab-pane>
          <el-tab-pane label="审核记录" name="records">
            <el-table :data="detail.records || []" size="small" empty-text="还没有审核记录"
                      @row-click="openRecordDv" :row-class-name="() => 'clickable'">
              <el-table-column label="时间" width="170">
                <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
              </el-table-column>
              <el-table-column label="类型" width="100">
                <template #default="{ row }">{{ typeLabel(row.reviewType) }}</template>
              </el-table-column>
              <el-table-column label="结论" width="150">
                <template #default="{ row }">
                  <el-tag :type="resultType(row.result)" size="small">{{ resultLabel(row.result) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="摘要" min-width="180">
                <template #default="{ row }">{{ briefSummary(row.summary) }}</template>
              </el-table-column>
            </el-table>
          </el-tab-pane>
        </el-tabs>
        <el-dialog v-model="dvVisible" :title="dvTitle" width="860px" top="6vh" append-to-body>
          <div v-if="dvLoading" class="hint">读取判定视图…</div>
          <DecisionView v-else-if="dvView" :view="dvView" />
          <div v-else class="hint">这条记录没有存档判定视图（视图上线前的旧记录，或该场景不产生判定视图）。</div>
        </el-dialog>
      </template>
      <template v-else-if="detail.id">
        <LeaseDocumentForm
          :mode="mode"
          :form="leaseForm"
          :files="detail.files || []"
          :contract="null"
          :extracting="extracting"
          @upload="uploadSlot"
          @download="download"
          @remove-file="removeFile"
        />
        <div class="drawer-actions">
          <el-button v-if="mode === 'edit'" type="primary" @click="saveLease">保存</el-button>
        </div>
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
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import LeaseDocumentForm from './LeaseDocumentForm.vue'
import DecisionView from '../components/DecisionView.vue'
import {
  addReviewRecord, auditReviewDocument, createDocumentCategory, createReviewDocument, deleteDocumentCategory,
  deleteReviewDocument, deleteReviewFile, downloadReviewFile, extractLeaseDocument, getDocumentTree, getLeaseExtractStatus, getRecordDecisionView, getReviewDocument, getReviewDocuments,
  renameDocumentCategory, updateReviewDocument, uploadReviewFile, auditReviewDocumentStream
} from '../api'

const props = defineProps({ stage: { type: String, required: true } })

const rows = ref([])
const tree = ref([])
const libraryId = ref(null)
const categoryName = ref('')
const libraryName = ref('')
const dlg = ref(false)
const drawer = ref(false)
const catDlg = ref(false)
const renameDlg = ref(false)
const catName = ref('')
const renameId = ref(null)
const renameName = ref('')
const form = ref({ name: '', reviewText: '' })
const detail = ref({})
const mode = ref('view')
const auditTab = ref('contract')
const extracting = ref(false)
const leaseForm = reactive(blankLeaseForm())
const auditing = ref(false)
const auditSteps = ref([])
const AUDIT_FLOW = [
  { key: 'doc', label: '读取单据' },
  { key: 'scene', label: '匹配审核场景' },
  { key: 'facts', label: '读取表单和合同附件' },
  { key: 'judge', label: '对照已发布规则判定' },
  { key: 'save', label: '写入审核记录' }
]
const scenarioMissing = ref(false)
const auditResult = ref([])
const auditNote = ref('')
const rulesMissing = ref(false)
const rulesMissingName = ref('当前')
const manual = ref({ result: 'PASS', summary: '' })

const typeWord = computed(() => '单据类型')
const currentLabel = computed(() => `${categoryName.value || '分类'} / ${libraryName.value || typeWord.value}`)
const isLease = computed(() => detail.value.scenario === 'lease' || detail.value.typeCode === 'lease')
const leaseAuditResult = computed(() => (auditResult.value || []).filter(item => item.result !== 'UNCONFIGURED'))
function isLeaseLib(lib) {
  return lib.scenario === 'lease' || !!lib.leaseSegment
}
function isLeaseGroupStart(category, lib) {
  if (!isLeaseLib(lib)) return false
  return (category.libraries || []).find(isLeaseLib) === lib
}

// 审核记录点击回看判定视图
const dvVisible = ref(false)
const dvLoading = ref(false)
const dvView = ref(null)
const dvTitle = ref('判定视图')

async function openRecordDv(row) {
  dvTitle.value = `判定视图 · ${row.reviewType === 'precheck' ? '预审' : row.reviewType === 'stock_scan' ? '存量扫描' : '单据审核'} ${formatTime(row.createdAt)}`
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
const drawerTitle = computed(() => {
  const action = { view: '查看', edit: '修改', audit: '审核' }[mode.value] || ''
  return `${action} ${detail.value.name || '单据'}`
})
const shown = computed(() => rows.value.filter(row => row.libraryId === libraryId.value))

onMounted(load)
watch(() => props.stage, () => {
  drawer.value = false
  load()
})

async function load() {
  const [nextTree, nextRows] = await Promise.all([getDocumentTree(props.stage), getReviewDocuments(props.stage)])
  tree.value = nextTree
  rows.value = nextRows
  const flat = tree.value.flatMap(c => (c.libraries || []).map(lib => ({ c, lib })))
  const current = flat.find(x => x.lib.id === libraryId.value)
  if (current) pick(current.c, current.lib)
  else if (flat[0]) pick(flat[0].c, flat[0].lib)
  else clearLibrary(tree.value[0])
}
function clearLibrary(category) {
  libraryId.value = null
  categoryName.value = category?.name || ''
  libraryName.value = ''
}
function pick(category, lib) {
  libraryId.value = lib.id
  categoryName.value = category.name
  libraryName.value = lib.name
}
function openCreate() {
  if (!libraryId.value) {
    ElMessage.warning('先选择一个单据类型')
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
    await openAction(created, 'edit')
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  }
}
async function openAction(row, nextMode) {
  auditResult.value = []
  auditNote.value = ''
  auditSteps.value = []
  scenarioMissing.value = false
  rulesMissing.value = false
  mode.value = nextMode
  auditTab.value = 'contract'
  detail.value = await getReviewDocument(row.id)
  showLatest()
  manual.value = { result: 'PASS', summary: '' }
  drawer.value = true
}
function showLatest() {
  const latest = (detail.value.versions || [])[0]
  if (latest) {
    applyLeaseForm(latest.form)
    detail.value.auditContract = latest.auditContract || detail.value.auditContract
    return
  }
  applyLeaseForm(detail.value.form)
}
function applyLeaseForm(source) {
  const next = blankLeaseForm()
  if (source && typeof source === 'object') Object.assign(next, source)
  next.partiesA = Array.isArray(next.partiesA) ? next.partiesA : []
  next.partiesB = Array.isArray(next.partiesB) ? next.partiesB : []
  next.partiesC = Array.isArray(next.partiesC) ? next.partiesC : []
  Object.keys(leaseForm).forEach(key => delete leaseForm[key])
  Object.assign(leaseForm, next)
}
function blankLeaseForm() {
  return {
    tradeType: '物业租赁', applyDate: '', onExchange: '', leaseTradeMethod: '',
    subleaseSupport: '', partiesA: [], partiesB: [], partiesC: [],
    contractNo: '', signType: '', propertyPick: '手动输入', propertyName: '', tenantAddress: '',
    leaseArea: '', ownership: '', guidePrice: '', rentType: '', splitUnitPrice: '', leaseStart: '',
    leaseEnd: '', rentIncrease: '', freePeriod: '', deposit: '', purpose: '', waterFee: '',
    electricFee: '', gasFee: '', propertyFee: '', otherFee: '', remark: ''
  }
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
  await uploadSlot(null, file)
}
async function waitExtraction(id) {
  const deadline = Date.now() + 180000
  while (Date.now() < deadline) {
    const status = await getLeaseExtractStatus(id)
    if (status.state !== 'RUNNING') return status
    await new Promise(resolve => setTimeout(resolve, 1000))
  }
  return { state: 'FAILED', message: '合同附件抽取超时，请稍后重新打开查看' }
}
async function uploadSlot(slot, file) {
  const id = detail.value.id
  const body = new FormData()
  body.append('file', file)
  if (slot) body.append('slot', slot)
  try {
    await uploadReviewFile(id, body)
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '上传失败，请重试')
    return
  }
  if (slot === 'contract') {
    try {
      extracting.value = true
      const extracted = await extractLeaseDocument(id)
      if (detail.value.id === id) {
        detail.value = extracted
        showLatest()
      }
      const status = await waitExtraction(id)
      if (detail.value.id === id) {
        detail.value = await getReviewDocument(id)
        showLatest()
        if (status.state === 'DONE') {
          ElMessage.success('已从合同附件回填表单并生成审核契约')
        } else {
          ElMessage.error('合同已上传，但' + (status.message || '审核契约生成失败'))
        }
      }
    } catch (e) {
      ElMessage.error('合同已上传，但表单回填失败：' + (e.response?.data?.message || e.message || '请稍后重试'))
    } finally {
      extracting.value = false
    }
  } else {
    try {
      detail.value = await getReviewDocument(id)
      ElMessage.success('上传成功')
    } catch (e) {
      ElMessage.warning('文件已上传成功，但页面刷新失败，请重新打开查看')
    }
  }
  try {
    await load()
  } catch (e) {
    ElMessage.warning('文件已上传成功，列表刷新失败，稍后可重新进入页面查看')
  }
}
async function saveLease() {
  try {
    detail.value = await updateReviewDocument(detail.value.id, { form: { ...leaseForm }, note: '修改表单' })
    showLatest()
    await load()
    ElMessage.success('已保存，审核契约已更新')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  }
}
async function removeDocument(row) {
  try {
    await ElMessageBox.confirm(`删除单据「${row.name || row.externalNo}」。`, '删除单据', { type: 'warning', confirmButtonText: '删除' })
  } catch { return }
  await deleteReviewDocument(row.id)
  if (detail.value.id === row.id) drawer.value = false
  await load()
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
function dateOf(v) {
  return formatTime(v).slice(0, 10)
}
function timeOf(v) {
  return formatTime(v).slice(11, 19)
}
function originLabel(v) {
  return { manual: '手工录入', precheck: '预审' }[v] || v || '—'
}
function segmentLabel(v) {
  return { GOVERNMENT: '政府物业', COLLECTIVE: '集体物业' }[v] || '—'
}
function joinNames(list) {
  return (list || []).join('、') || '未配置'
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
  const detailText = libs.length
    ? `分类「${category.name}」下的 ${libs.length} 个单据库会归到「未分类」。`
    : `删除分类「${category.name}」。`
  try {
    await ElMessageBox.confirm(detailText, '删除分类', { type: 'warning', confirmButtonText: '删除' })
  } catch { return }
  try {
    await deleteDocumentCategory(category.id)
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '删除失败')
  }
}
async function runAudit() {
  const guided = isLease.value
  if (guided && !(detail.value.scenarios || []).length) {
    scenarioMissing.value = true
    ElMessage.warning('请先配置审核场景')
    return
  }
  auditing.value = true
  auditNote.value = guided ? '' : '附件未纳入本次判定。'
  rulesMissing.value = false
  auditResult.value = []
  beginAuditSteps()
  try {
    auditResult.value = await auditReviewDocumentStream(detail.value.id, applyAuditStep)
    detail.value = await getReviewDocument(detail.value.id)
    await load()
    finishAuditSteps(true)
    const missing = (auditResult.value || []).find(item => item.result === 'UNCONFIGURED')
    if (guided && missing) {
      rulesMissing.value = true
      rulesMissingName.value = missing.scenarioName || '当前'
      ElMessage.warning('请先在规则集发布可执行规则')
    }
  } catch (e) {
    finishAuditSteps(false)
    ElMessage.error(e?.response?.data?.message || e?.message || '审核失败')
  } finally {
    auditing.value = false
  }
}
function beginAuditSteps() {
  auditSteps.value = AUDIT_FLOW.map((step, index) => ({
    ...step,
    state: index === 0 ? 'run' : 'wait',
    detail: ''
  }))
}
function applyAuditStep(event) {
  if (!event?.key) return
  const steps = auditSteps.value.map(step => ({ ...step }))
  const index = steps.findIndex(step => step.key === event.key)
  const next = {
    key: event.key,
    label: event.label || (index >= 0 ? steps[index].label : event.key),
    state: event.state || 'run',
    detail: event.detail || ''
  }
  if (index >= 0) steps[index] = next
  else steps.push(next)
  if (next.state === 'run') {
    const order = AUDIT_FLOW.map(step => step.key)
    const at = order.indexOf(next.key)
    steps.forEach((step, i) => {
      if (order.indexOf(step.key) > at) steps[i] = { ...step, state: 'wait', detail: '' }
    })
  }
  auditSteps.value = steps
}
function finishAuditSteps(ok) {
  auditSteps.value = auditSteps.value.map(step => {
    if (ok) return { ...step, state: 'done' }
    if (step.state === 'run') return { ...step, state: 'fail', detail: step.detail || '这一步没有完成' }
    return step
  })
}
function typeLabel(v) {
  return { precheck: '预审', stock_scan: '存量扫描', manual: '手工登记', document: '单据审核' }[v] || '—'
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
function cellValue(value) {
  if (value == null || value === '') return '—'
  if (Array.isArray(value)) return value.map(item => item?.name || item?.title || '').filter(Boolean).join('、') || '—'
  if (typeof value === 'object') return JSON.stringify(value)
  return String(value)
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
  return raw.length > 240 ? raw.slice(0, 240) + '…' : raw
}
</script>

<style scoped>
:deep(.clickable) { cursor: pointer; }
.wrap { display: flex; gap: 14px; align-items: flex-start; }
.libs { width: 248px; flex: none; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 12px; }
.lib-actions { display: flex; gap: 8px; margin-bottom: 12px; }
.cat { margin-bottom: 12px; }
.cat-name { display: flex; align-items: center; justify-content: space-between; gap: 4px; font-size: 12px; color: #8b99ad; margin-bottom: 6px; }
.when { display: flex; flex-direction: column; line-height: 1.35; font-variant-numeric: tabular-nums; }
.when span:last-child { color: #8b99ad; }
.cat-name > span:first-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cat-ops { display: flex; flex: none; }
.cat-ops .el-button { margin-left: 0; padding: 0 2px; height: auto; }
.grp-name { padding: 8px 10px; border-radius: 6px; font-size: 13px; }
.lib { display: flex; align-items: center; justify-content: space-between; gap: 6px; padding: 8px 10px; border-radius: 6px; cursor: pointer; font-size: 13px; }
.lib.child { position: relative; padding-left: 26px; color: #5a6b82; }
.lib.child::before { content: ''; position: absolute; left: 14px; top: 6px; bottom: 6px; border-left: 1px solid #d5deea; }
.lib-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lib-side { display: flex; align-items: center; flex: none; }
.lib-side .el-button { margin-left: 0; padding: 0 2px; height: auto; }
.lib:hover { background: #f2f6fb; }
.lib.on { background: #eaf2fc; color: #1e4e8c; font-weight: 700; }
.lib em { font-style: normal; color: #8b99ad; margin-right: 2px; }
.main { flex: 1; min-width: 0; }
.sub { margin: 22px 0 10px; font-size: 15px; }
.basis { margin: 12px 0 0; color: #5d6d82; font-size: 13px; line-height: 1.6; }
.audit-card { margin-top: 10px; padding: 10px 12px; background: #f7f9fc; border-radius: 8px; font-size: 13px; line-height: 1.6; }
.record-block { margin: 12px 0; border: 1px solid #e5e6eb; border-radius: 4px; overflow: hidden; }
.record-block h3 { margin: 0; padding: 8px 12px; background: #f7f8fa; border-bottom: 1px solid #e5e6eb; border-left: 3px solid #1f4e89; font-size: 13px; font-weight: 600; }
.drawer-actions { margin-top: 12px; }
.audit-head { margin-bottom: 12px; }
.audit-steps { list-style: none; margin: 0 0 12px; padding: 0; border: 1px solid #e5e6eb; border-radius: 4px; overflow: hidden; }
.audit-steps li { display: flex; align-items: flex-start; gap: 8px; padding: 8px 12px; font-size: 13px; line-height: 1.45; background: #fff; border-left: 3px solid transparent; }
.audit-steps li + li { border-top: 1px solid #eef1f5; }
.audit-steps li.run { background: #f7f8fa; border-left-color: #1f4e89; }
.audit-steps li.done { color: #1e4e8c; }
.audit-steps li.wait { color: #8b99ad; }
.audit-steps li.fail { color: #c45656; border-left-color: #c45656; background: #fdf6f6; }
.audit-steps i { width: 8px; height: 8px; margin-top: 5px; border-radius: 50%; background: #d5dde8; flex: none; }
.audit-steps li.run i { background: #1f4e89; animation: audit-pulse 1s ease-in-out infinite; }
.audit-steps li.done i { background: #1f4e89; }
.audit-steps li.fail i { background: #c45656; }
.audit-steps div { min-width: 0; }
.audit-steps em { display: block; margin-top: 2px; font-style: normal; color: #5d6d82; font-size: 12px; }
.audit-steps li.wait em { color: #8b99ad; }
@keyframes audit-pulse { 50% { opacity: 0.35; } }
.audit-tabs { margin-top: 4px; }
.audit-tabs :deep(.el-tabs__header) { margin-bottom: 12px; }
.hint a { color: #1f4e89; }
.block { margin-top: 16px; border: 1px solid #e5e6eb; border-radius: 4px; overflow: hidden; background: #fff; }
.block h3 { margin: 0; padding: 8px 12px; background: #f7f8fa; border-bottom: 1px solid #e5e6eb; border-left: 3px solid #1f4e89; font-size: 13px; font-weight: 600; }
.block .hint { margin: 8px 12px; }
</style>
