<template>
  <div>
    <h2 class="pt">审核场景</h2>
    <p class="pdesc">一个审核场景可以勾选业务单据库、知识库、规则集和本体库。没有勾选业务单据库的场景不参与审核。在单据里点立即审核，只审核当前这一条。</p>
    <div style="margin-bottom: 14px">
      <el-button type="primary" @click="openCreate">＋ 新建场景</el-button>
      <el-button @click="router.push('/inspection')">存量扫描</el-button>
    </div>
    <el-radio-group v-model="typeTab" style="margin-bottom: 12px">
      <el-radio-button value="ALL">全部</el-radio-button>
      <el-radio-button value="asset">资产处置</el-radio-button>
      <el-radio-button value="guarantee">对外担保</el-radio-button>
      <el-radio-button value="lease">资产租赁</el-radio-button>
    </el-radio-group>
    <el-card shadow="never">
      <el-table :data="visibleScenarios" stripe empty-text="还没有审核场景">
        <el-table-column prop="name" label="场景名称" min-width="140" />
        <el-table-column label="业务类型" width="110">
          <template #default="{ row }">{{ docTypeLabel(row.docType) }}</template>
        </el-table-column>
        <el-table-column label="条线" width="120">
          <template #default="{ row }">{{ segmentLabel(row.leaseSegment) }}</template>
        </el-table-column>
        <el-table-column label="业务单据库" min-width="150">
          <template #default="{ row }">{{ joinNames(row.documentLibraryNames) }}</template>
        </el-table-column>
        <el-table-column label="知识库" min-width="150">
          <template #default="{ row }">{{ joinNames(row.libraryNames) }}</template>
        </el-table-column>
        <el-table-column label="规则集" min-width="150">
          <template #default="{ row }">{{ joinNames(row.ruleSetNames) }}</template>
        </el-table-column>
        <el-table-column label="本体库" min-width="150">
          <template #default="{ row }">{{ joinNames(row.ontologyLibraryNames) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">配置</el-button>
            <el-button link @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dlg" :title="form.id ? '配置审核场景' : '新建审核场景'" width="760px">
      <el-form label-width="100px">
        <el-form-item label="场景名称"><el-input v-model="form.name" maxlength="128" /></el-form-item>
        <el-form-item label="所属条线">
          <el-select v-model="form.leaseSegment" style="width: 100%" @change="onSegmentChange">
            <el-option label="非租赁场景（不绑条线）" value="" />
            <el-option label="政府物业租赁" value="GOVERNMENT" />
            <el-option label="集体物业租赁" value="COLLECTIVE" />
          </el-select>
        </el-form-item>
        <el-form-item label="说明"><el-input v-model="form.remark" type="textarea" :rows="2" /></el-form-item>
        <el-form-item label="业务单据库">
          <LibraryChecks :model-value="form.documentLibraryIds" :tree="documentPickTree"
                         empty="还没有单据库" @update:model-value="onDocumentsChange" />
          <div class="hint">按业务类型分组；勾选资产租赁下的条线会自动带出「所属条线」。</div>
        </el-form-item>
        <el-form-item label="知识库">
          <LibraryChecks v-model="form.libraryIds" :tree="filteredKnowledgeTree" empty="该业务类型下还没有知识库" />
        </el-form-item>
        <el-form-item label="规则集">
          <LibraryChecks v-model="form.ruleSetIds" :tree="filteredRuleTree" empty="该业务类型下还没有规则集" />
        </el-form-item>
        <el-form-item label="本体库">
          <LibraryChecks v-model="form.ontologyLibraryIds" :tree="filteredOntologyTree" empty="该业务类型下还没有本体库" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dlg = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, defineComponent, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElCheckbox, ElCheckboxGroup, ElMessage, ElMessageBox } from 'element-plus'
import { createReviewScenario, deleteReviewScenario, getReviewScenarios, updateReviewScenario } from '../api'

const LibraryChecks = defineComponent({
  props: { modelValue: { type: Array, default: () => [] }, tree: { type: Array, default: () => [] }, empty: String },
  emits: ['update:modelValue'],
  setup(props, { emit }) {
    return () => {
      const groups = (props.tree || []).filter(category => (category.libraries || []).length)
      const checks = groups.map(category => {
        const items = (category.libraries || []).map(lib => h(ElCheckbox, {
          value: lib.id,
          key: lib.id,
          class: { 'pick-child': lib.groupCode === 'LEASE' }
        }, () => lib.name))
        return h('div', { class: 'pick-group', key: 'g' + category.id }, category.id === 'LEASE'
          ? [
              h('div', { class: 'pick-cat' }, category.name),
              h('div', { class: 'pick-children' }, items)
            ]
          : items)
      })
      return h('div', { class: 'pick' }, [
        h(ElCheckboxGroup, {
          modelValue: props.modelValue,
          'onUpdate:modelValue': value => emit('update:modelValue', value)
        }, () => checks),
        groups.length ? null : h('div', { class: 'hint' }, props.empty)
      ])
    }
  }
})

const router = useRouter()
const documentTree = ref([])
const knowledgeTree = ref([])
const ruleTree = ref([])
const ontologyTree = ref([])
const scenarios = ref([])
const dlg = ref(false)
const saving = ref(false)
const form = ref(blank())
const typeTab = ref('ALL')

const visibleScenarios = computed(() => scenarios.value.filter(row =>
  typeTab.value === 'ALL' || (row.docType || '') === typeTab.value))

// 四类库统一按业务类型分组：资产租赁作为父级，政府 / 集体物业租赁为子项
const GROUP_ORDER = ['ASSET', 'GUARANTEE', 'LEASE', 'OTHER']
const GROUP_NAMES = { ASSET: '资产处置', GUARANTEE: '对外担保', LEASE: '资产租赁', OTHER: '未归集' }
const SCENARIO_GROUPS = { asset: 'ASSET', guarantee: 'GUARANTEE', lease: 'LEASE' }
const LEASE_SEGMENT_ORDER = { GOVERNMENT: 0, COLLECTIVE: 1 }
function flattenLibraries(tree) {
  return (tree || []).flatMap(category => category.libraries || [])
}
function groupCodeOf(lib) {
  if (lib?.groupCode) return lib.groupCode
  return SCENARIO_GROUPS[lib?.scenario || ''] || 'OTHER'
}
const documentById = computed(() => new Map(flattenLibraries(documentTree.value).map(lib => [lib.id, lib])))
const knowledgeById = computed(() => new Map(flattenLibraries(knowledgeTree.value).map(lib => [lib.id, lib])))
const ruleById = computed(() => new Map(flattenLibraries(ruleTree.value).map(lib => [lib.id, lib])))
const ontologyById = computed(() => new Map(flattenLibraries(ontologyTree.value).map(lib => [lib.id, lib])))

function buildPickTree(tree, accept) {
  const libs = flattenLibraries(tree).filter(accept)
  return GROUP_ORDER.map(code => {
    const libraries = libs
      .filter(lib => groupCodeOf(lib) === code)
      .sort((a, b) =>
        (LEASE_SEGMENT_ORDER[a.leaseSegment] ?? 9) - (LEASE_SEGMENT_ORDER[b.leaseSegment] ?? 9) || a.id - b.id)
      .map(lib => ({ ...lib, groupCode: code }))
    return libraries.length ? { id: code, name: GROUP_NAMES[code], libraries } : null
  }).filter(Boolean)
}

// 业务单据库常驻按业务类型分组：资产租赁下展开政府 / 集体两个条线
const documentPickTree = computed(() => buildPickTree(documentTree.value, () => true))

// 已勾选单据库决定当前业务类型与条线；知识库 / 规则集 / 本体库只显示同业务类型、同条线的项
const documentScope = computed(() => {
  const id = (form.value.documentLibraryIds || [])[0]
  const lib = id != null ? documentById.value.get(id) : null
  return { group: lib ? groupCodeOf(lib) : '', segment: form.value.leaseSegment || '' }
})
function inDocumentScope(lib) {
  const { group, segment } = documentScope.value
  if ((lib.leaseSegment || '') !== segment) return false
  return !group || groupCodeOf(lib) === group
}
const filteredKnowledgeTree = computed(() => buildPickTree(knowledgeTree.value, inDocumentScope))
const filteredRuleTree = computed(() => buildPickTree(ruleTree.value, inDocumentScope))
const filteredOntologyTree = computed(() => buildPickTree(ontologyTree.value, inDocumentScope))

function segmentLabel(segment) {
  return { GOVERNMENT: '政府物业租赁', COLLECTIVE: '集体物业租赁' }[segment] || '—'
}

function docTypeLabel(docType) {
  return { asset: '资产处置', guarantee: '对外担保', lease: '资产租赁' }[docType] || '—'
}

const LINK_MAPS = {
  documentLibraryIds: documentById,
  libraryIds: knowledgeById,
  ruleSetIds: ruleById,
  ontologyLibraryIds: ontologyById
}
function pruneLinks(keys, group, segment) {
  for (const key of keys) {
    const byId = LINK_MAPS[key]
    const current = form.value[key] || []
    form.value[key] = current.filter(id => {
      const lib = byId.value.get(id)
      if (!lib) return false
      if ((lib.leaseSegment || '') !== segment) return false
      return !group || groupCodeOf(lib) === group
    })
  }
}
function sameDocKind(lib, picked) {
  if ((lib.scenario || '') !== (picked.scenario || '')) return false
  if ((picked.scenario || '') !== 'lease') return true
  return (lib.leaseSegment || '') === (picked.leaseSegment || '')
}

// 单据库勾选决定业务类型与条线：跨类型 / 跨条线时静默改为本次勾选项，并清掉不匹配的库
function onDocumentsChange(ids) {
  const previous = form.value.documentLibraryIds || []
  const next = [...(ids || [])]
  const added = next.find(id => !previous.includes(id))
  if (added == null) {
    form.value.documentLibraryIds = next
    if (form.value.leaseSegment && !next.some(id => documentById.value.get(id)?.scenario === 'lease')) {
      form.value.leaseSegment = ''
      const group = next.length ? groupCodeOf(documentById.value.get(next[0])) : ''
      pruneLinks(['libraryIds', 'ruleSetIds', 'ontologyLibraryIds'], group, '')
    }
    return
  }
  const picked = documentById.value.get(added)
  if (!picked) {
    form.value.documentLibraryIds = next
    return
  }
  form.value.documentLibraryIds = next.filter(id => {
    const lib = documentById.value.get(id)
    return lib && sameDocKind(lib, picked)
  })
  const segment = picked.scenario === 'lease' ? (picked.leaseSegment || '') : ''
  form.value.leaseSegment = segment
  pruneLinks(['libraryIds', 'ruleSetIds', 'ontologyLibraryIds'], groupCodeOf(picked), segment)
}

// 手动切条线：反向清掉不匹配的勾选（不弹提示）
function onSegmentChange() {
  const segment = form.value.leaseSegment || ''
  form.value.documentLibraryIds = (form.value.documentLibraryIds || []).filter(id =>
    (documentById.value.get(id)?.leaseSegment || '') === segment)
  const doc = form.value.documentLibraryIds.length
    ? documentById.value.get(form.value.documentLibraryIds[0])
    : null
  const group = doc ? groupCodeOf(doc) : (segment ? 'LEASE' : '')
  pruneLinks(['libraryIds', 'ruleSetIds', 'ontologyLibraryIds'], group, segment)
}

onMounted(load)

async function load() {
  const data = await getReviewScenarios()
  documentTree.value = data.documentTree || []
  knowledgeTree.value = data.knowledgeTree || []
  ruleTree.value = data.ruleTree || []
  ontologyTree.value = data.ontologyTree || []
  scenarios.value = data.scenarios || []
}
function blank() {
  return {
    id: null, name: '', remark: '', leaseSegment: '',
    documentLibraryIds: [], libraryIds: [], ruleSetIds: [], ontologyLibraryIds: []
  }
}
function openCreate() {
  form.value = blank()
  dlg.value = true
}
function openEdit(row) {
  form.value = {
    id: row.id,
    name: row.name,
    remark: row.remark || '',
    leaseSegment: row.leaseSegment || '',
    documentLibraryIds: [...(row.documentLibraryIds || [])],
    libraryIds: [...(row.libraryIds || [])],
    ruleSetIds: [...(row.ruleSetIds || [])],
    ontologyLibraryIds: [...(row.ontologyLibraryIds || [])]
  }
  const doc = form.value.documentLibraryIds.length
    ? documentById.value.get(form.value.documentLibraryIds[0])
    : null
  if (doc) {
    pruneLinks(['libraryIds', 'ruleSetIds', 'ontologyLibraryIds'],
      groupCodeOf(doc), form.value.leaseSegment || '')
  }
  dlg.value = true
}
async function save() {
  const hasLeaseDoc = form.value.documentLibraryIds.some(id => documentById.value.get(id)?.scenario === 'lease')
  if (form.value.leaseSegment && !hasLeaseDoc) {
    ElMessage.warning('租赁审核场景必须勾选对应的资产租赁单据库')
    return
  }
  saving.value = true
  const body = {
    name: form.value.name,
    remark: form.value.remark,
    leaseSegment: form.value.leaseSegment || undefined,
    documentLibraryIds: form.value.documentLibraryIds,
    libraryIds: form.value.libraryIds,
    ruleSetIds: form.value.ruleSetIds,
    ontologyLibraryIds: form.value.ontologyLibraryIds
  }
  try {
    if (form.value.id) await updateReviewScenario(form.value.id, body)
    else await createReviewScenario(body)
    dlg.value = false
    await load()
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  } finally {
    saving.value = false
  }
}
async function remove(row) {
  try {
    await ElMessageBox.confirm(`删除审核场景「${row.name}」？已勾选的库会一并去掉。`, '删除场景', { type: 'warning' })
  } catch {
    return
  }
  await deleteReviewScenario(row.id)
  await load()
  ElMessage.success('已删除')
}
function joinNames(list) {
  const names = list || []
  if (!names.length) return '未配置'
  return names.length > 3 ? names.slice(0, 3).join('、') + ' 等 ' + names.length + ' 个' : names.join('、')
}
</script>

<style scoped>
.hint { color: #8b99ad; font-size: 13px; }
.pick { max-height: 190px; overflow: auto; width: 100%; border: 1px solid var(--line, #e5eaf1); border-radius: 8px; padding: 8px 12px; }
.pick :deep(.pick-group) { display: flex; flex-wrap: wrap; align-items: center; margin: 4px 0; }
.pick :deep(.pick-group:first-child) { margin-top: 0; }
.pick :deep(.pick-cat) { width: 100%; font-size: 12px; color: #8b99ad; line-height: 22px; }
.pick :deep(.pick-children) { display: flex; flex-wrap: wrap; margin-left: 4px; padding-left: 12px; border-left: 1px dashed #d7dfeb; }
.pick :deep(.el-checkbox) { margin-right: 14px; height: 26px; }
</style>
