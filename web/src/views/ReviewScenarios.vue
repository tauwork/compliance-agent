<template>
  <div>
    <h2 class="pt">审核场景</h2>
    <p class="pdesc">一个审核场景可以勾选业务单据库、知识库、规则集和本体库。没有勾选业务单据库的场景不参与审核。在单据里点立即审核，只审核当前这一条。</p>
    <div style="margin-bottom: 14px">
      <el-button type="primary" @click="openCreate">＋ 新建场景</el-button>
      <el-button @click="router.push('/inspection')">存量扫描</el-button>
    </div>
    <el-card shadow="never">
      <el-table :data="scenarios" stripe empty-text="还没有审核场景">
        <el-table-column prop="name" label="场景名称" min-width="140" />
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
        <el-form-item label="说明"><el-input v-model="form.remark" type="textarea" :rows="2" /></el-form-item>
        <el-form-item label="业务单据库">
          <LibraryChecks v-model="form.documentLibraryIds" :tree="documentTree" empty="还没有单据库" />
        </el-form-item>
        <el-form-item label="知识库">
          <LibraryChecks v-model="form.libraryIds" :tree="knowledgeTree" empty="还没有知识库" />
        </el-form-item>
        <el-form-item label="规则集">
          <LibraryChecks v-model="form.ruleSetIds" :tree="ruleTree" empty="还没有规则集" />
        </el-form-item>
        <el-form-item label="本体库">
          <LibraryChecks v-model="form.ontologyLibraryIds" :tree="ontologyTree" empty="还没有本体库" />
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
import { defineComponent, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElCheckbox, ElCheckboxGroup, ElMessage, ElMessageBox } from 'element-plus'
import { createReviewScenario, deleteReviewScenario, getReviewScenarios, updateReviewScenario } from '../api'

const LibraryChecks = defineComponent({
  props: { modelValue: { type: Array, default: () => [] }, tree: { type: Array, default: () => [] }, empty: String },
  emits: ['update:modelValue'],
  setup(props, { emit }) {
    return () => h('div', { class: 'pick' }, [
      h(ElCheckboxGroup, {
        modelValue: props.modelValue,
        'onUpdate:modelValue': value => emit('update:modelValue', value)
      }, () => (props.tree || []).flatMap(category => {
        const libs = category.libraries || []
        if (!libs.length) return []
        return [
          h('div', { class: 'pick-cat', key: 'c' + category.id }, category.name),
          ...libs.map(lib => h(ElCheckbox, { value: lib.id, key: lib.id }, () => lib.name))
        ]
      })),
      !(props.tree || []).some(category => (category.libraries || []).length)
        ? h('div', { class: 'hint' }, props.empty)
        : null
    ])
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
  return { id: null, name: '', remark: '', documentLibraryIds: [], libraryIds: [], ruleSetIds: [], ontologyLibraryIds: [] }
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
    documentLibraryIds: [...(row.documentLibraryIds || [])],
    libraryIds: [...(row.libraryIds || [])],
    ruleSetIds: [...(row.ruleSetIds || [])],
    ontologyLibraryIds: [...(row.ontologyLibraryIds || [])]
  }
  dlg.value = true
}
async function save() {
  saving.value = true
  const body = {
    name: form.value.name,
    remark: form.value.remark,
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
.pick { max-height: 160px; overflow: auto; width: 100%; border: 1px solid var(--line, #e5eaf1); border-radius: 8px; padding: 8px 12px; }
.pick :deep(.el-checkbox) { margin-right: 14px; }
.pick-cat { margin: 6px 0 2px; font-size: 12px; color: #8b99ad; }
</style>
