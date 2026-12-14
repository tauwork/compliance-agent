<template>
  <div class="wrap">
    <aside class="libs">
      <div class="lib-actions">
        <el-button size="small" @click="catDlg = true">新建分类</el-button>
        <el-button size="small" type="primary" @click="openSet">新建规则集</el-button>
      </div>
      <div v-for="c in tree" :key="c.id" class="cat">
        <div class="cat-name">
          <span>{{ c.name }}</span>
          <span class="cat-ops">
            <el-button link size="small" @click="openRename(c)">修改</el-button>
            <el-button link size="small" type="danger" @click="removeCategory(c)">删除</el-button>
          </span>
        </div>
        <div v-for="set in c.sets" :key="set.id" class="lib" :class="{ on: setId === set.id }"
             @click="pick(c, set)">
          <span>{{ set.name }}</span>
          <em>{{ set.ruleCount }}</em>
        </div>
      </div>
    </aside>

    <div class="main">
      <h2 class="pt">规则集</h2>
      <p class="pdesc">{{ currentLabel }}。预审和巡检按每条规则自己的场景判定。需要人决定的差异在下面的待办里处理，通过后才进入预审。</p>

      <el-card v-if="pendingReviews.length" shadow="never" class="review-board">
        <div class="bar">
          <b>规则审核 {{ pendingReviews.length }}</b>
          <el-button v-if="reviewCount('new_rule')" size="small" type="primary" plain @click="approveNewRules">批量通过新规则</el-button>
          <el-radio-group v-model="reviewType" size="small">
            <el-radio-button value="all">全部</el-radio-button>
            <el-radio-button value="conflict">冲突 {{ reviewCount('conflict') }}</el-radio-button>
            <el-radio-button value="update">建议更新 {{ reviewCount('update') }}</el-radio-button>
            <el-radio-button value="new_rule">新规则 {{ reviewCount('new_rule') }}</el-radio-button>
            <el-radio-button value="add_basis">补充依据 {{ reviewCount('add_basis') }}</el-radio-button>
            <el-radio-button value="coverage">覆盖范围 {{ reviewCount('coverage') }}</el-radio-button>
          </el-radio-group>
        </div>
        <div v-for="item in shownReviews" :key="item.id" class="review-card">
          <div class="review-top">
            <b>{{ reviewTitle(item.decisionType) }}</b>
            <span class="hint">{{ item.scopeLabel || '未限定适用范围' }} · {{ item.clauseNo || '条款' }}</span>
          </div>
          <div class="hint">{{ item.detail }}</div>
          <div v-if="item.itemText" class="review-text">{{ item.itemText }}</div>
          <div class="review-cols">
            <div>
              <div class="hint">现行</div>
              <div v-if="item.left">{{ item.left.name }}（{{ item.left.severity }}）</div>
              <div v-if="item.left">{{ explainDsl(item.left.dsl) }}</div>
              <div v-else class="hint">还没有已发布规则</div>
            </div>
            <div>
              <div class="hint">这次拆出</div>
              <div v-if="item.decisionType === 'update'">{{ item.proposedName }}（{{ item.proposedSeverity }}）</div>
              <div v-else-if="item.right">{{ item.right.name }}（{{ item.right.severity }}）</div>
              <div>{{ item.decisionType === 'update' ? explainDsl(item.proposedDsl) : explainDsl(item.right && item.right.dsl) }}</div>
            </div>
          </div>
          <div class="ops">
            <el-button v-for="action in reviewActions(item.decisionType)" :key="action.resolution" size="small"
                       :type="action.type" @click="resolveReview(item, action)">{{ action.label }}</el-button>
          </div>
        </div>
      </el-card>

      <el-row :gutter="12">
        <el-col :span="6" v-for="c in cards" :key="c.label">
          <el-card shadow="never" class="kpi"><div class="k">{{ c.label }}</div><div class="v">{{ c.value }}</div></el-card>
        </el-col>
      </el-row>

      <el-card shadow="never" style="margin-top: 14px">
        <div class="bar">
          <el-radio-group v-model="source">
            <el-radio-button value="all">全部</el-radio-button>
            <el-radio-button value="ai">AI拆解</el-radio-button>
            <el-radio-button value="builtin">内置</el-radio-button>
          </el-radio-group>
          <el-select v-model="status" style="width: 140px">
            <el-option label="全部状态" value="all" />
            <el-option label="草稿" value="draft" />
            <el-option label="已发布" value="published" />
            <el-option label="已驳回" value="rejected" />
          </el-select>
        </div>
        <div class="filters">
          <el-input v-model="keyword" placeholder="编号 / 规则名" clearable style="width: 200px" />
          <el-select v-model="clauseRef" filterable style="width: 220px">
            <el-option label="全部依据" value="all" />
            <el-option v-for="o in clauseOptions" :key="o.value" :label="`${o.value}（${o.count}）`" :value="o.value" />
          </el-select>
          <el-select v-model="severity" style="width: 120px">
            <el-option label="全部级别" value="all" />
            <el-option label="红" value="红" />
            <el-option label="黄" value="黄" />
            <el-option label="蓝" value="蓝" />
          </el-select>
          <el-select v-model="scenario" style="width: 140px">
            <el-option label="全部场景" value="all" />
            <el-option label="资产租赁" value="lease" />
            <el-option label="资产处置" value="asset" />
            <el-option label="对外担保" value="guarantee" />
          </el-select>
          <el-select v-model="enabled" style="width: 120px">
            <el-option label="全部启停" value="all" />
            <el-option label="已启用" value="on" />
            <el-option label="已停用" value="off" />
          </el-select>
          <el-button @click="resetFilters">重置</el-button>
          <span class="hint">共 {{ shown.length }} / {{ inSet.length }} 条</span>
        </div>
        <el-table :data="shown" stripe style="margin-top: 12px" @row-click="openRow" empty-text="这个规则集下没有符合条件的规则">
          <el-table-column prop="code" label="编号" width="120" />
          <el-table-column prop="name" label="规则" min-width="180" show-overflow-tooltip />
          <el-table-column label="场景" width="110">
            <template #default="{ row }">{{ scenarioName(row.scenario) }}</template>
          </el-table-column>
          <el-table-column label="级别" width="80">
            <template #default="{ row }">
              <el-tag :type="row.severity === '红' ? 'danger' : 'warning'" size="small">{{ row.severity }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="来源" width="100">
            <template #default="{ row }">
              <el-tag :type="isAi(row) ? 'success' : 'info'" size="small">{{ isAi(row) ? 'AI拆解' : '内置' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">{{ statusText(row.status) }}</template>
          </el-table-column>
          <el-table-column prop="clauseRef" label="依据" min-width="180" show-overflow-tooltip />
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch :model-value="row.enabled" @click.stop @change="toggle(row)" />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="150">
            <template #default="{ row }">
              <el-button v-if="row.status === 'draft'" link type="primary" @click.stop="transit(row, 'publish')">发布</el-button>
              <el-button v-if="row.status === 'draft'" link type="danger" @click.stop="transit(row, 'reject')">驳回</el-button>
              <el-button link @click.stop="openRow(row)">条件</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>

    <el-dialog v-model="open" :title="active ? `${active.code} ${active.name}` : '规则'" width="640px">
      <template v-if="active">
        <div class="meta">{{ scenarioName(active.scenario) }} · {{ statusText(active.status) }} · {{ active.clauseRef || '未填依据' }}</div>
        <div v-if="sources.length" class="rule-source">
          <div class="source-title">出处</div>
          <div v-for="s in sources" :key="s.id" class="source-row">
            <div><b>{{ s.policyTitle || ('政策 #' + s.policyId) }}</b></div>
            <div v-if="s.chapterPath" class="hint">{{ s.chapterPath }}</div>
            <div class="hint">
              {{ s.clauseNo || s.clauseKey || '条款' }}
              <template v-if="s.pageNo"> · 第 {{ s.pageNo }} 页</template>
              <template v-if="s.generationMode"> · {{ s.generationMode === 'llm' ? 'LLM 生成' : '规则生成' }}</template>
            </div>
            <blockquote v-if="s.evidenceQuote" class="evidence-quote">
              <div class="evidence-head">
                模型引用
                <el-tag v-if="s.evidenceMatched === false" type="danger" size="small">与条款不一致</el-tag>
              </div>
              {{ s.evidenceQuote }}
            </blockquote>
            <blockquote v-if="s.quote"><span class="src-label">条款原文</span>{{ s.quote }}</blockquote>
          </div>
        </div>
        <el-form label-width="90px">
          <el-form-item label="所属规则集">
            <el-select :model-value="active.setId" style="width: 100%" @change="move">
              <el-option-group v-for="c in tree" :key="c.id" :label="c.name">
                <el-option v-for="set in c.sets" :key="set.id" :label="set.name" :value="set.id" />
              </el-option-group>
            </el-select>
          </el-form-item>
        </el-form>
        <div v-for="(c, i) in conditions" :key="i" class="cond">
          <b>{{ c.field }}</b>
          <span>{{ opText(c.op) }}</span>
          <b>{{ c.value }}</b>
        </div>
        <div v-if="!conditions.length" class="meta">这条规则没有可解析的条件。</div>
      </template>
    </el-dialog>

    <el-dialog v-model="catDlg" title="新建分类" width="420px">
      <el-input v-model="catName" placeholder="例如：财务制度" />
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

    <el-dialog v-model="setDlg" title="新建规则集" width="460px">
      <el-form label-width="80px">
        <el-form-item label="所属分类">
          <el-select v-model="setForm.categoryId" style="width: 100%">
            <el-option v-for="c in tree" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="setForm.name" /></el-form-item>
        <el-form-item label="说明"><el-input v-model="setForm.description" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="setDlg = false">取消</el-button>
        <el-button type="primary" @click="addSet">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="pointDlg.visible" title="发布前归点" width="560px">
      <p class="hint" style="margin: 0 0 10px">发布规则必须挂到判定点上（审核叙事的固定关卡）；门槛/变动/过渡类可再选角色。</p>
      <div v-for="(row, ri) in pointDlg.rows" :key="row.id" class="point-row">
        <div class="point-label">{{ row.label }}</div>
        <div class="point-selects">
          <el-select v-model="row.point" placeholder="判定点（必选）" filterable style="width: 260px">
            <el-option v-for="p in points" :key="p.code" :label="`${p.name}（${p.code}）`" :value="p.code" />
          </el-select>
          <el-select v-model="row.role" placeholder="角色（选填）" clearable filterable style="width: 180px">
            <el-option v-for="r in roles" :key="r.code" :label="`${r.name}（${r.code}）`" :value="r.code" />
          </el-select>
        </div>
        <div v-if="pointDlg.rows.length > 1" class="point-index">{{ ri + 1 }}</div>
      </div>
      <template #footer>
        <el-button @click="pointDlg.visible = false">取消</el-button>
        <el-button type="primary" @click="confirmPoints">确认发布</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { assignRuleSet, createRuleCategory, createRuleSet, deleteRuleCategory, getDecisionPoints, getRuleReviews, getRuleSource, getRuleTree, getRules, renameRuleCategory, resolveRuleReview, ruleTransition, toggleRule } from '../api'
import { scenarioName } from '../revise'

const tree = ref([])
const rules = ref([])
const setId = ref(null)
const categoryName = ref('')
const setName = ref('')
const source = ref('all')
const status = ref('all')
const keyword = ref('')
const severity = ref('all')
const scenario = ref('all')
const enabled = ref('all')
const clauseRef = ref('all')
const open = ref(false)
const active = ref(null)
const sources = ref([])
const catDlg = ref(false)
const renameDlg = ref(false)
const renameId = ref(null)
const renameName = ref('')
const setDlg = ref(false)
const catName = ref('')
const setForm = ref({ categoryId: null, name: '', description: '' })

// 归点：发布前必选判定点（目录 = lease-decision-view.yml 纯域词汇）
const points = ref([])
const roles = ref([])
const pointDlg = ref({ visible: false, rows: [] })
const PUBLISH_RESOLUTIONS = ['approve', 'pick_left', 'pick_right']

const currentLabel = computed(() => `${categoryName.value || '分类'} / ${setName.value || '规则集'}`)
const inSet = computed(() => rules.value.filter(r => r.setId === setId.value))
const clauseOptions = computed(() => {
  const counts = new Map()
  for (const r of inSet.value) {
    const key = r.clauseRef || '未填依据'
    counts.set(key, (counts.get(key) || 0) + 1)
  }
  return [...counts.entries()]
    .sort((a, b) => a[0].localeCompare(b[0], 'zh'))
    .map(([value, count]) => ({ value, count }))
})
const cards = computed(() => [
  { label: '规则', value: inSet.value.length },
  { label: '已发布', value: inSet.value.filter(r => r.status === 'published' && r.enabled).length },
  { label: 'AI草稿', value: inSet.value.filter(r => isAi(r) && r.status === 'draft').length },
  { label: '已停用', value: inSet.value.filter(r => !r.enabled).length }
])
const shown = computed(() => inSet.value.filter(r => {
  if (source.value === 'ai' && !isAi(r)) return false
  if (source.value === 'builtin' && isAi(r)) return false
  if (status.value !== 'all' && r.status !== status.value) return false
  if (severity.value !== 'all' && r.severity !== severity.value) return false
  if (scenario.value !== 'all' && r.scenario !== scenario.value) return false
  if (enabled.value === 'on' && !r.enabled) return false
  if (enabled.value === 'off' && r.enabled) return false
  if (clauseRef.value !== 'all' && (r.clauseRef || '未填依据') !== clauseRef.value) return false
  const q = keyword.value.trim().toLowerCase()
  if (q) {
    const text = `${r.code || ''} ${r.name || ''} ${r.clauseRef || ''}`.toLowerCase()
    if (!text.includes(q)) return false
  }
  return true
}))
function resetFilters() {
  keyword.value = ''
  severity.value = 'all'
  scenario.value = 'all'
  enabled.value = 'all'
  clauseRef.value = 'all'
  source.value = 'all'
  status.value = 'all'
}
const conditions = computed(() => {
  if (!active.value?.dsl) return []
  try {
    const parsed = JSON.parse(active.value.dsl)
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
})

function isAi(row) {
  return String(row.code || '').startsWith('D-')
}
function statusText(s) {
  return { draft: '草稿', trial: '试跑', published: '已发布', rejected: '已驳回' }[s] || s
}
function opText(op) {
  return { eq: '等于', neq: '不等于', gt: '大于', gte: '大于等于', lt: '小于', lte: '小于等于', in: '属于', lt_field: '低于' }[op] || op
}
const pendingReviews = ref([])
const reviewType = ref('all')
const shownReviews = computed(() => reviewType.value === 'all'
  ? pendingReviews.value
  : pendingReviews.value.filter(item => item.decisionType === reviewType.value))
function reviewCount(type) {
  return pendingReviews.value.filter(item => item.decisionType === type).length
}
function reviewTitle(type) {
  return { conflict: '结论冲突', update: '建议更新', new_rule: '新规则', add_basis: '补充依据', coverage: '覆盖范围' }[type] || type
}
function reviewActions(type) {
  if (type === 'conflict') return [{ resolution: 'pick_left', label: '采用左边', type: 'primary' }, { resolution: 'pick_right', label: '采用右边', type: '' }]
  if (type === 'update') return [{ resolution: 'keep_published', label: '保留现行', type: '' }, { resolution: 'replace', label: '替换为新标准', type: 'primary' }]
  if (type === 'new_rule') return [{ resolution: 'approve', label: '通过', type: 'primary' }, { resolution: 'reject', label: '驳回', type: 'danger' }]
  if (type === 'add_basis') return [{ resolution: 'add_basis', label: '补上依据', type: 'primary' }, { resolution: 'skip_basis', label: '不补', type: '' }]
  return [{ resolution: 'keep_both', label: '两条都进入预审', type: 'primary' }, { resolution: 'keep_wider', label: '只留更宽的一条', type: '' }]
}
function explainDsl(dsl) {
  if (!dsl) return ''
  try {
    const conds = typeof dsl === 'string' ? JSON.parse(dsl) : dsl
    if (!Array.isArray(conds)) return String(dsl)
    return conds.map(c => {
      if (c.field === 'declaration_material' && c.op === 'stated') {
        return `材料「${c.value}」应当写明：${c.content}`
      }
      if (c.field === 'declaration_material' && c.op === 'submitted') {
        return `应当提交材料「${c.value}」`
      }
      return `${c.field}${opText(c.op)}${Array.isArray(c.value) ? c.value.join('、') : c.value === '' ? '空' : c.value}`
    }).join('，并且')
  } catch {
    return String(dsl)
  }
}
async function loadReviews() {
  pendingReviews.value = await getRuleReviews(null, 'pending')
}
async function resolveReview(item, action) {
  if (PUBLISH_RESOLUTIONS.includes(action.resolution)) {
    openPointDlg([item], action.resolution, 'review')
    return
  }
  await resolveRuleReview(item.id, action.resolution)
  ElMessage.success('已处理')
  await Promise.all([loadReviews(), load()])
}
async function approveNewRules() {
  const rows = pendingReviews.value.filter(item => item.decisionType === 'new_rule')
  if (!rows.length) return
  openPointDlg(rows, 'approve', 'review')
}
function openPointDlg(items, resolution, mode) {
  pointDlg.value.rows = items.map(item => ({
    id: item.id,
    label: `${item.proposedName || (item.right && item.right.name) || (item.left && item.left.name) || '规则'}（${item.decisionType === 'new_rule' ? '新规则' : item.decisionType === 'conflict' ? '冲突采用' : '发布'}）`,
    resolution,
    mode,
    point: '',
    role: ''
  }))
  pointDlg.value.visible = true
}
async function confirmPoints() {
  const missing = pointDlg.value.rows.filter(row => !row.point)
  if (missing.length) {
    ElMessage.warning('每条规则都要选择判定点')
    return
  }
  for (const row of pointDlg.value.rows) {
    try {
      if (row.mode === 'transition') {
        await ruleTransition(row.id, 'publish', row.point, row.role || null)
      } else {
        await resolveRuleReview(row.id, row.resolution, row.point, row.role || null)
      }
    } catch (e) {
      ElMessage.error(e.response?.data?.message || e.response?.data || '发布失败')
      await Promise.all([loadReviews(), load()])
      return
    }
  }
  const count = pointDlg.value.rows.length
  pointDlg.value = { visible: false, rows: [] }
  ElMessage.success(`已发布 ${count} 条规则`)
  await Promise.all([loadReviews(), load()])
}

async function load() {
  const [nextTree, nextRules] = await Promise.all([getRuleTree(), getRules(), loadReviews()])
  tree.value = nextTree
  rules.value = nextRules
  const flat = tree.value.flatMap(c => (c.sets || []).map(set => ({ c, set })))
  const current = flat.find(x => x.set.id === setId.value)
  if (current) pick(current.c, current.set)
  else {
    const lease = flat.find(x => x.set.scenario === 'lease' && Number(x.set.ruleCount) > 0)
    const fullest = [...flat].sort((a, b) => Number(b.set.ruleCount) - Number(a.set.ruleCount))[0]
    const preferred = lease || (fullest && Number(fullest.set.ruleCount) > 0 ? fullest : flat[0])
    if (preferred) pick(preferred.c, preferred.set)
  }
}
function pick(category, set) {
  setId.value = set.id
  categoryName.value = category.name
  setName.value = set.name
  setForm.value.categoryId = category.id
  clauseRef.value = 'all'
}
async function openRow(row) {
  active.value = row
  open.value = true
  sources.value = []
  try {
    sources.value = await getRuleSource(row.id)
  } catch {
    // 老规则可能还没有 rule_source，详情页仍展示规则本身
  }
}
function openSet() {
  if (!setForm.value.categoryId && tree.value[0]) setForm.value.categoryId = tree.value[0].id
  setDlg.value = true
}
async function toggle(row) {
  try {
    await toggleRule(row.id)
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '启停失败')
  }
}
async function transit(row, action) {
  if (action === 'publish') {
    openPointDlg([{ id: row.id, proposedName: row.name, right: { name: row.name }, decisionType: 'draft' }], null, 'transition')
    return
  }
  try {
    await ElMessageBox.confirm(`驳回「${row.name}」后，它不会参与判定。`, '驳回规则')
  } catch { return }
  try {
    await ruleTransition(row.id, action)
    ElMessage.success('已驳回')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '操作失败')
  }
}
async function move(nextId) {
  if (!active.value || nextId === active.value.setId) return
  try {
    const saved = await assignRuleSet(active.value.id, nextId)
    active.value = saved
    ElMessage.success('已调整所属规则集')
    await load()
    active.value = rules.value.find(r => r.id === saved.id) || saved
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '调整失败')
  }
}
async function addCategory() {
  if (!catName.value.trim()) return
  await createRuleCategory(catName.value.trim())
  catName.value = ''
  catDlg.value = false
  await load()
}
function openRename(category) {
  renameId.value = category.id
  renameName.value = category.name
  renameDlg.value = true
}
async function saveRename() {
  if (!renameName.value.trim()) {
    ElMessage.warning('填写分类名称')
    return
  }
  try {
    await renameRuleCategory(renameId.value, renameName.value.trim())
    renameDlg.value = false
    ElMessage.success('已修改分类名称')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '修改失败')
  }
}
async function removeCategory(category) {
  const sets = category.sets || []
  const ruleCount = sets.reduce((n, set) => n + (set.ruleCount || 0), 0)
  const detail = sets.length
    ? `分类「${category.name}」下的 ${sets.length} 个规则集会一起删除。${ruleCount ? `其中 ${ruleCount} 条规则改放到「未归集」。` : ''}`
    : `删除分类「${category.name}」。`
  try {
    await ElMessageBox.confirm(detail, '删除分类', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
  } catch { return }
  try {
    await deleteRuleCategory(category.id)
    ElMessage.success('已删除分类')
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '删除失败')
  }
}
async function addSet() {
  if (!setForm.value.name.trim() || !setForm.value.categoryId) {
    ElMessage.warning('选择分类并填写规则集名称')
    return
  }
  const created = await createRuleSet({ ...setForm.value, name: setForm.value.name.trim() })
  setDlg.value = false
  setForm.value = { ...setForm.value, name: '', description: '' }
  await load()
  const category = tree.value.find(c => c.id === created.categoryId)
  const set = category?.sets.find(s => s.id === created.id)
  if (category && set) pick(category, set)
}

async function loadPoints() {
  try {
    const data = await getDecisionPoints()
    points.value = data.points || []
    roles.value = data.roles || []
  } catch {
    // 目录接口不可用时，发布动作会被后端校验拦住
  }
}

onMounted(() => {
  load()
  loadPoints()
})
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
.review-board { margin: 14px 0; }
.review-card { border-top: 1px solid #eef1f6; padding: 12px 0; }
.review-top { display: flex; justify-content: space-between; gap: 12px; margin-bottom: 4px; }
.review-text { color: #3d4d63; line-height: 1.6; margin: 6px 0; }
.review-cols { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin: 8px 0; }
.ops { display: flex; gap: 8px; }
.point-row { display: flex; align-items: center; gap: 10px; padding: 8px 0; border-bottom: 1px dashed #eef1f6; }
.point-label { flex: 1; font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.point-selects { display: flex; gap: 8px; flex: none; }
.point-index { color: #8b99ad; font-size: 12px; width: 16px; text-align: right; }
.kpi .k { color: #7b8aa0; font-size: 12px; }
.kpi .v { font-size: 22px; font-weight: 700; margin-top: 4px; }
.bar { display: flex; align-items: center; gap: 12px; }
.filters { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-top: 10px; }
.meta { color: #7b8aa0; font-size: 13px; margin-bottom: 10px; }
.cond { display: flex; gap: 8px; padding: 8px 0; border-bottom: 1px solid #f0f3f8; font-size: 13px; }
.cond span { color: #7b8aa0; }
.rule-source { border: 1px solid #e6edf7; background: #f8fbff; border-radius: 8px; padding: 10px 12px; margin-bottom: 12px; }
.source-title { font-weight: 700; margin-bottom: 6px; }
.source-row { padding: 6px 0; border-top: 1px dashed #e1e9f5; font-size: 13px; }
.source-row:first-of-type { border-top: none; }
.source-row blockquote { margin: 6px 0 0; padding: 6px 10px; background: #fff; border-left: 3px solid #a9c3e8; color: #46566d; white-space: pre-wrap; }
.evidence-quote { border-left-color: #e6a23c !important; background: #fffaf2 !important; }
.evidence-head { font-size: 12px; color: #8a6d3b; margin-bottom: 4px; display: flex; align-items: center; gap: 8px; }
.src-label { display: block; font-size: 12px; color: #8a94a6; margin-bottom: 2px; }
</style>
