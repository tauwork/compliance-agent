<template>
  <div>
    <h2 class="pt">审核场景</h2>
    <p class="pdesc">一个审核场景指定依据哪些知识库，并添加本场景启用的规则。同一类单据可以建立多个场景。</p>
    <div style="margin-bottom: 14px">
      <el-button type="primary" @click="openCreate">＋ 新建场景</el-button>
      <el-button @click="router.push('/inspection')">存量扫描</el-button>
    </div>
    <el-card shadow="never">
      <el-table :data="scenarios" stripe empty-text="还没有审核场景">
        <el-table-column prop="name" label="场景名称" min-width="140" />
        <el-table-column label="适用单据" width="120">
          <template #default="{ row }">{{ typeLabel(row.docType) }}</template>
        </el-table-column>
        <el-table-column label="知识库" min-width="180">
          <template #default="{ row }">{{ (row.libraryNames || []).join('、') || '未配置' }}</template>
        </el-table-column>
        <el-table-column label="规则" min-width="220">
          <template #default="{ row }">{{ ruleText(row) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">配置</el-button>
            <el-button link @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dlg" :title="form.id ? '配置审核场景' : '新建审核场景'" width="680px">
      <el-form label-width="90px">
        <el-form-item label="场景名称"><el-input v-model="form.name" maxlength="128" /></el-form-item>
        <el-form-item label="适用单据">
          <el-select v-model="form.docType" clearable placeholder="不限" style="width: 100%">
            <el-option label="不限" value="" />
            <el-option label="资产处置" value="asset" />
            <el-option label="对外担保" value="guarantee" />
            <el-option label="资产租赁" value="lease" />
          </el-select>
        </el-form-item>
        <el-form-item label="说明"><el-input v-model="form.remark" type="textarea" :rows="2" /></el-form-item>
        <el-form-item label="知识库">
          <el-checkbox-group v-model="form.libraryIds">
            <el-checkbox v-for="lib in libraries" :key="lib.id" :value="lib.id">{{ lib.name }}</el-checkbox>
          </el-checkbox-group>
          <div v-if="!libraries.length" class="hint">还没有知识库</div>
        </el-form-item>
        <el-form-item label="规则">
          <el-input v-model="ruleKeyword" placeholder="按编号或名称筛选" clearable />
          <div class="rules">
            <el-checkbox-group v-model="form.ruleIds">
              <el-checkbox v-for="rule in shownRules" :key="rule.id" :value="rule.id">
                {{ rule.code }} {{ rule.name }}
                <span class="meta">{{ typeLabel(rule.scenario) }} · {{ rule.severity }}</span>
              </el-checkbox>
            </el-checkbox-group>
            <div v-if="!shownRules.length" class="hint">没有匹配的规则</div>
          </div>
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
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createReviewScenario, deleteReviewScenario, getReviewScenarios, updateReviewScenario } from '../api'

const router = useRouter()
const libraries = ref([])
const rules = ref([])
const scenarios = ref([])
const dlg = ref(false)
const saving = ref(false)
const ruleKeyword = ref('')
const form = ref(blank())

const shownRules = computed(() => {
  const q = ruleKeyword.value.trim()
  if (!q) return rules.value
  return rules.value.filter(rule => (rule.code + rule.name).includes(q))
})

onMounted(load)

async function load() {
  const data = await getReviewScenarios()
  libraries.value = data.libraries || []
  rules.value = data.rules || []
  scenarios.value = data.scenarios || []
}
function blank() {
  return { id: null, name: '', docType: '', remark: '', libraryIds: [], ruleIds: [] }
}
function openCreate() {
  form.value = blank()
  ruleKeyword.value = ''
  dlg.value = true
}
function openEdit(row) {
  form.value = {
    id: row.id,
    name: row.name,
    docType: row.docType || '',
    remark: row.remark || '',
    libraryIds: [...(row.libraryIds || [])],
    ruleIds: [...(row.ruleIds || [])]
  }
  ruleKeyword.value = ''
  dlg.value = true
}
async function save() {
  saving.value = true
  const body = {
    name: form.value.name,
    docType: form.value.docType || null,
    remark: form.value.remark,
    libraryIds: form.value.libraryIds,
    ruleIds: form.value.ruleIds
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
    await ElMessageBox.confirm(`删除审核场景「${row.name}」？已挂上的库和规则会一并去掉。`, '删除场景', { type: 'warning' })
  } catch {
    return
  }
  await deleteReviewScenario(row.id)
  await load()
  ElMessage.success('已删除')
}
function typeLabel(v) {
  return { asset: '资产处置', guarantee: '对外担保', lease: '资产租赁' }[v] || '不限'
}
function ruleText(row) {
  const names = (row.rules || []).map(rule => rule.name).filter(Boolean)
  if (!names.length) return '未添加'
  return names.length > 3 ? names.slice(0, 3).join('、') + ' 等 ' + names.length + ' 条' : names.join('、')
}
</script>

<style scoped>
.hint { color: #8b99ad; font-size: 13px; }
.rules { max-height: 240px; overflow: auto; margin-top: 8px; border: 1px solid var(--line, #e5eaf1); border-radius: 8px; padding: 8px 12px; }
.rules .el-checkbox { display: flex; height: auto; margin: 4px 0; white-space: normal; }
.meta { color: #8b99ad; margin-left: 6px; }
</style>
