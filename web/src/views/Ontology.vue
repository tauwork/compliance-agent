<template>
  <div class="wrap">
    <aside class="libs">
      <div class="lib-actions">
        <el-button size="small" @click="catDlg = true">新建分类</el-button>
        <el-button size="small" type="primary" @click="openLibrary">新建本体库</el-button>
      </div>
      <div v-for="c in visibleTree" :key="c.id" class="cat">
        <div class="cat-name">
          <span>{{ c.name }}</span>
          <span class="cat-ops">
            <el-button link size="small" @click="openRename(c)">修改</el-button>
            <el-button link size="small" type="danger" @click="removeCategory(c)">删除</el-button>
          </span>
        </div>
        <template v-for="lib in c.libraries" :key="lib.id">
          <!-- 租赁分组标题只做分组，不可点击；叶子才是本体库 -->
          <div v-if="isLeaseGroupStart(c, lib)" class="grp-name">资产租赁</div>
          <div class="lib" :class="{ on: libraryId === lib.id, child: isLeaseLib(lib) }" @click="pick(c, lib)">
            <span>{{ lib.name }}</span>
            <em>{{ lib.itemCount }}</em>
          </div>
        </template>
      </div>
    </aside>
    <div class="main">
      <h2 class="pt">本体库</h2>
      <p class="pdesc">{{ currentLabel }}。概念来自知识库拆解出的义务和控制点，按本体库归集后可供审核场景选用。</p>
      <el-card shadow="never">
        <el-table :data="shown" stripe empty-text="这个本体库下还没有概念">
          <el-table-column prop="policyTitle" label="来源政策" min-width="180" show-overflow-tooltip />
          <el-table-column prop="clauseNo" label="条款" width="90" />
          <el-table-column prop="description" label="义务" min-width="220" show-overflow-tooltip />
          <el-table-column prop="dept" label="责任部门" width="110" />
          <el-table-column prop="threshold" label="阈值" width="140" show-overflow-tooltip />
          <el-table-column prop="stages" label="业务环节" width="120" />
          <el-table-column prop="modes" label="检查方式" width="110" />
          <el-table-column prop="fields" label="核对字段" min-width="140" show-overflow-tooltip />
        </el-table>
      </el-card>
    </div>

    <el-dialog v-model="catDlg" title="新建分类" width="420px">
      <el-input v-model="catName" placeholder="例如：物业监管" />
      <template #footer>
        <el-button @click="catDlg = false">取消</el-button>
        <el-button type="primary" @click="addCategory">创建</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="renameDlg" title="修改分类" width="420px">
      <el-input v-model="renameName" />
      <template #footer>
        <el-button @click="renameDlg = false">取消</el-button>
        <el-button type="primary" @click="saveRename">保存</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="libDlg" title="新建本体库" width="460px">
      <el-form label-width="80px">
        <el-form-item label="所属分类">
          <el-select v-model="libForm.categoryId" style="width: 100%">
            <el-option v-for="c in tree" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="libForm.name" /></el-form-item>
        <el-form-item label="说明"><el-input v-model="libForm.description" /></el-form-item>
        <el-form-item label="业务类型">
          <el-select v-model="libForm.scenario" clearable placeholder="不预设业务类型" style="width: 100%">
            <el-option label="资产处置" value="asset" />
            <el-option label="对外担保" value="guarantee" />
            <el-option label="资产租赁" value="lease" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="libForm.scenario === 'lease'" label="租赁条线" required>
          <el-radio-group v-model="libForm.leaseSegment">
            <el-radio-button value="GOVERNMENT">政府物业租赁</el-radio-button>
            <el-radio-button value="COLLECTIVE">集体物业租赁</el-radio-button>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="libDlg = false">取消</el-button>
        <el-button type="primary" @click="addLibrary">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createOntologyCategory, createOntologyLibrary, deleteOntologyCategory, getOntology, getOntologyTree,
  renameOntologyCategory
} from '../api'

const tree = ref([])
const rows = ref([])
const libraryId = ref(null)
const categoryName = ref('')
const libraryName = ref('')
const catDlg = ref(false)
const renameDlg = ref(false)
const libDlg = ref(false)
const catName = ref('')
const renameId = ref(null)
const renameName = ref('')
const libForm = ref({ categoryId: null, name: '', description: '', scenario: '', leaseSegment: '' })

const GROUP_ORDER = { asset: 0, guarantee: 1, lease: 2 }
function isLeaseLib(lib) {
  return lib.scenario === 'lease'
}
function isLeaseGroupStart(category, lib) {
  if (!isLeaseLib(lib)) return false
  return (category.libraries || []).find(isLeaseLib) === lib
}
// 按业务类型排序，保证「资产租赁」下的两个条线相邻；样式与知识库 / 规则集一致
const visibleTree = computed(() => tree.value.map(category => ({
  ...category,
  libraries: (category.libraries || []).slice().sort((a, b) =>
    (GROUP_ORDER[a.scenario] ?? 9) - (GROUP_ORDER[b.scenario] ?? 9) || a.id - b.id)
})))

const currentLabel = computed(() => `${categoryName.value || '分类'} / ${libraryName.value || '本体库'}`)
const shown = computed(() => rows.value.filter(row => row.libraryId === libraryId.value))

onMounted(load)

async function load() {
  const [nextTree, nextRows] = await Promise.all([getOntologyTree(), getOntology()])
  tree.value = nextTree
  rows.value = nextRows
  const flat = visibleTree.value.flatMap(c => (c.libraries || []).map(lib => ({ c, lib })))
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
  await createOntologyCategory(catName.value.trim())
  catName.value = ''
  catDlg.value = false
  await load()
}
async function saveRename() {
  if (!renameName.value.trim()) return
  await renameOntologyCategory(renameId.value, renameName.value.trim())
  renameDlg.value = false
  await load()
}
async function removeCategory(category) {
  try {
    await ElMessageBox.confirm(`删除分类「${category.name}」后，下面的本体库会一起删除，概念改放到「未归集」。`, '删除分类', { type: 'warning' })
  } catch { return }
  try {
    await deleteOntologyCategory(category.id)
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '删除失败')
  }
}
async function addLibrary() {
  if (!libForm.value.name.trim() || !libForm.value.categoryId) {
    ElMessage.warning('选择分类并填写本体库名称')
    return
  }
  if (libForm.value.scenario === 'lease' && !libForm.value.leaseSegment) {
    ElMessage.warning('租赁本体库必须选择租赁条线（政府物业 / 集体物业）')
    return
  }
  const created = await createOntologyLibrary({
    categoryId: libForm.value.categoryId,
    name: libForm.value.name.trim(),
    description: libForm.value.description,
    scenario: libForm.value.scenario || undefined,
    leaseSegment: libForm.value.scenario === 'lease' ? libForm.value.leaseSegment : undefined
  })
  libDlg.value = false
  libForm.value = { ...libForm.value, name: '', description: '' }
  await load()
  const category = tree.value.find(c => c.id === created.categoryId)
  const lib = category?.libraries.find(item => item.id === created.id)
  if (category && lib) pick(category, lib)
}
</script>

<style scoped>
.wrap { display: flex; gap: 14px; align-items: flex-start; }
.libs { width: 220px; flex: none; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 12px; }
.lib-actions { display: flex; gap: 8px; margin-bottom: 12px; }
.cat { margin-bottom: 12px; }
.cat-name { display: flex; align-items: center; justify-content: space-between; gap: 4px; font-size: 12px; color: #8b99ad; margin-bottom: 6px; }
.grp-name { padding: 8px 10px; border-radius: 6px; font-size: 13px; }
.cat-name > span:first-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cat-ops { display: flex; flex: none; }
.cat-ops .el-button { margin-left: 0; padding: 0 2px; height: auto; }
.lib { display: flex; justify-content: space-between; padding: 8px 10px; border-radius: 6px; cursor: pointer; font-size: 13px; }
.lib.child { position: relative; padding-left: 26px; color: #5a6b82; }
.lib.child::before { content: ''; position: absolute; left: 14px; top: 6px; bottom: 6px; border-left: 1px solid #d5deea; }
.lib:hover { background: #f2f6fb; }
.lib.on { background: #eaf2fc; color: #1e4e8c; font-weight: 700; }
.lib em { font-style: normal; color: #8b99ad; }
.main { flex: 1; min-width: 0; }
</style>
