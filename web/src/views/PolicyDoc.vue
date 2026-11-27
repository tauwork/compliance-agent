<template>
  <el-empty v-if="denied" description="当前角色不能查看这份政策所在的知识库">
    <el-button type="primary" @click="$router.push('/policies')">返回政策法规库</el-button>
  </el-empty>
  <div v-else-if="policy">
    <div class="head">
      <div>
        <el-button link @click="$router.push('/policies')">返回政策法规库</el-button>
        <h2 class="pt">{{ policy.title }}</h2>
        <p class="pdesc">{{ policy.docNo || '—' }} · {{ policy.issuer }} · 生效 {{ policy.effectDate || '—' }}</p>
      </div>
      <div class="head-side">
        <el-tag :type="policy.validity === 'expired' ? 'info' : 'success'">{{ policy.validity === 'expired' ? '过期政策' : '有效政策' }}</el-tag>
        <el-date-picker v-model="expireDate" type="date" value-format="YYYY-MM-DD" placeholder="失效日期，空为长期有效"
                        @change="saveExpire" />
      </div>
    </div>

    <el-tabs v-model="tab">
      <el-tab-pane :label="`条款 ${clauseViews.length}`" name="clauses">
        <div class="bar">
          <span class="hint">
            条款是引用单位：规则、问答与审计都指向条款；分片是检索单位，可在「分片」页编辑。
            条款正文来自原文，人工修订第 1 部分分片时会同步回条款。
          </span>
          <el-button size="small" :loading="clauseBusy" @click="loadClauses">刷新</el-button>
        </div>
        <el-empty v-if="!clauseViews.length" description="还没有条款。可到「分片」页重新分片，或检查正文条号体例。" />
        <el-table v-else :data="clauseRows" stripe row-key="id" empty-text="还没有条款">
          <el-table-column type="expand">
            <template #default="{ row }">
              <div class="clause-body">
                <div class="clause-text">{{ row.content || '（空）' }}</div>
                <div class="clause-sub">
                  <div>
                    <b>所属分片（{{ row.chunks.length }}）</b>
                    <div v-if="!row.chunks.length" class="hint">该条款没有启用的分片</div>
                    <div v-for="k in row.chunks" :key="k.id" class="line">
                      #{{ k.seq }} · {{ chunkLabel(k) }}
                      <el-tag v-if="k.revisedBy === 'human'" size="small" type="warning" style="margin-left: 6px">人工修订</el-tag>
                    </div>
                  </div>
                  <div>
                    <b>义务（{{ row.obligations.length }}）</b>
                    <div v-if="!row.obligations.length" class="hint">尚未拆出义务</div>
                    <div v-for="o in row.obligations" :key="o.id" class="line">
                      {{ o.description }}
                      <span v-if="o.dept || o.threshold || o.deadline" class="hint">
                        {{ [o.dept, o.threshold, o.deadline].filter(Boolean).join(' · ') }}
                      </span>
                    </div>
                  </div>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column prop="clauseNo" label="条号" width="110" />
          <el-table-column prop="title" label="标题" min-width="200" show-overflow-tooltip />
          <el-table-column prop="path" label="章节路径" min-width="200" show-overflow-tooltip />
          <el-table-column label="页" width="70">
            <template #default="{ row }">{{ row.pageNo ? `P${row.pageNo}` : '—' }}</template>
          </el-table-column>
          <el-table-column label="分片" width="70">
            <template #default="{ row }">{{ row.chunks.length }}</template>
          </el-table-column>
          <el-table-column label="义务" width="70">
            <template #default="{ row }">{{ row.obligations.length }}</template>
          </el-table-column>
          <el-table-column label="来源" width="96">
            <template #default="{ row }">
              <el-tag v-if="row.revisedBy === 'human'" size="small" type="warning">人工修订</el-tag>
              <span v-else class="hint">AI</span>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane :label="`分片 ${chunks.length}`" name="chunks">
        <div class="bar">
          <span class="hint">条款与分片由同一份结构生成。人工改过的分片会标记「人工修订」，重新分片时保留内容。禁用后问答立即不再引用该分片（软失效，不删除原文）。</span>
          <el-button size="small" :loading="busy" @click="rebuild">重新分片</el-button>
        </div>
        <el-card v-for="c in chunks" :key="c.id" shadow="never" class="block">
          <div class="chunk-h">
            <b>#{{ c.seq }} {{ chunkLabel(c) }}</b>
            <span>
              <el-tag v-if="c.revisedBy === 'human'" size="small" type="warning" style="margin-right: 6px">人工修订</el-tag>
              <el-tag v-if="c.unitType && c.unitType !== 'clause'" size="small" type="info" style="margin-right: 6px">{{ unitLabel(c.unitType) }}</el-tag>
              <el-tag v-if="c.pageNo" size="small" type="info" style="margin-right: 6px">P{{ c.pageNo }}</el-tag>
              {{ c.charCount }} 字
            </span>
          </div>
          <div v-if="c.path" class="path">{{ c.path }}</div>
          <el-input v-model="c.content" type="textarea" :rows="4" />
          <div class="ops">
            <el-button size="small" type="primary" @click="save(c)">保存</el-button>
            <el-button size="small" type="danger" plain @click="disableChunk(c)">禁用（问答不再引用）</el-button>
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane :label="`问答 ${qas.length}`" name="qa">
        <div class="bar">
          <span class="hint">问答从分片生成，助手回答时会一并检索。人工录入的问答在重新生成时保留。</span>
          <div>
            <el-button size="small" @click="qaDlg = true">新增问答</el-button>
            <el-button size="small" type="primary" :loading="busy" @click="generate(false)">生成问答对</el-button>
            <el-button size="small" :loading="busy" @click="generate(true)">重新生成</el-button>
          </div>
        </div>
        <el-empty v-if="!qas.length" description="还没有问答。可以按分片生成，也可以手工新增。" />
        <el-card v-for="q in qas" :key="q.id" shadow="never" class="block">
          <div class="chunk-h">
            <el-tag size="small" :type="q.source === 'human' ? 'warning' : 'success'">{{ q.source === 'human' ? '人工' : '由分片生成' }}</el-tag>
            <el-button link type="danger" @click="removeQa(q)">删除</el-button>
          </div>
          <div class="q">问：{{ q.question }}</div>
          <div class="a">答：{{ q.answer }}</div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane :label="`规则 ${rules.length}`" name="rules">
        <div class="bar">
          <span class="hint">规则拆解保持原来的流水线。发布后进入 AI 规则库，并参与预审和巡检。</span>
          <el-button size="small" type="primary" :loading="decomposing" @click="runDecompose">发起拆解</el-button>
        </div>
        <el-table :data="rules" stripe empty-text="还没有规则。发起拆解后会出现在这里。">
          <el-table-column prop="code" label="编号" width="120" />
          <el-table-column prop="name" label="规则" min-width="180" />
          <el-table-column prop="severity" label="级别" width="80" />
          <el-table-column label="状态" width="100">
            <template #default="{ row }">{{ { draft: '草稿', published: '已发布', rejected: '已驳回', trial: '试跑' }[row.status] || row.status }}</template>
          </el-table-column>
          <el-table-column prop="clauseRef" label="依据" min-width="180" />
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="qaDlg" title="新增问答" width="520px">
      <el-form label-width="60px">
        <el-form-item label="问题"><el-input v-model="qaForm.question" /></el-form-item>
        <el-form-item label="答案"><el-input v-model="qaForm.answer" type="textarea" :rows="4" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="qaDlg = false">取消</el-button>
        <el-button type="primary" @click="addQa">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createQa, deleteChunk, deleteQa, decompose, generateQas, getChunks, getPolicy, getPolicyClauseView,
  getPolicyRules, getQas, rebuildChunks, saveChunk, updatePolicy
} from '../api'
import { session } from '../session'

const route = useRoute()
const denied = ref(false)
const policy = ref(null)
const expireDate = ref(null)
const tab = ref(route.query.tab === 'chunks' ? 'chunks' : 'clauses')
const chunks = ref([])
const clauseViews = ref([])
const clauseBusy = ref(false)
const qas = ref([])
const rules = ref([])
const busy = ref(false)
const decomposing = ref(false)
const qaDlg = ref(false)
const qaForm = ref({ question: '', answer: '' })

const id = () => route.params.id

const UNIT_LABEL = { chapter: '章', section: '节', table: '表格', preamble: '前言', paragraph: '段落', clause: '条款' }
function unitLabel(t) {
  return UNIT_LABEL[t] || t
}
// 分片头：条款片显示“第X条 · 第n部分”；章节/表格等非条款片显示类型
function chunkLabel(c) {
  if (c.unitType && c.unitType !== 'clause') {
    return `${unitLabel(c.unitType)} · ${c.heading || ''}`
  }
  if (c.partNo) {
    const m = /第\s*[一二三四五六七八九十百零〇两\d０-９]+\s*条/.exec(c.heading || '')
    const t = /第\s*[一二三四五六七八九十百零〇两\d０-９]+\s*条\s*[（(]([^）)]+)[）)]/.exec(c.heading || '')
    const no = m ? m[0] : (c.heading || '条款')
    return t ? `${no} · 第${c.partNo}部分 · ${t[1]}` : `${no} · 第${c.partNo}部分`
  }
  return c.heading
}

// 条款行：把义务与启用中的分片按 clauseId 挂到条款上，避免模板里反复查找
const clauseRows = computed(() => {
  const byClause = new Map()
  for (const k of chunks.value) {
    if (k.clauseId == null) continue
    const list = byClause.get(k.clauseId) || []
    list.push(k)
    byClause.set(k.clauseId, list)
  }
  return clauseViews.value.map(v => ({
    ...v.clause,
    obligations: v.obligations || [],
    chunks: byClause.get(v.clause.id) || []
  }))
})

async function loadClauses() {
  clauseBusy.value = true
  try {
    const d = await getPolicyClauseView(id())
    clauseViews.value = d.clauses || []
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '条款加载失败')
  } finally {
    clauseBusy.value = false
  }
}

onMounted(load)
async function load() {
  denied.value = false
  policy.value = await getPolicy(id())
  if (!session.libraryIds.map(Number).includes(Number(policy.value.libraryId))) {
    denied.value = true
    policy.value = null
    return
  }
  expireDate.value = policy.value.expireDate
  chunks.value = await getChunks(id())
  qas.value = await getQas(id())
  rules.value = await getPolicyRules(id())
  await loadClauses()
}
async function saveExpire() {
  policy.value = await updatePolicy(id(), { expireDate: expireDate.value, libraryId: policy.value.libraryId })
  ElMessage.success(policy.value.validity === 'expired' ? '已标为过期政策' : '已标为有效政策')
}
async function rebuild() {
  try {
    await ElMessageBox.confirm('重新分片会按原文重算结构：人工修订的分片内容保留，其余分片按新结构更新，已失效的分片不再展示。', '重新分片')
  } catch { return }
  busy.value = true
  try {
    chunks.value = await rebuildChunks(id())
    await loadClauses()
    const kept = chunks.value.filter(x => x.revisedBy === 'human').length
    ElMessage.success(kept
      ? `已分成 ${chunks.value.length} 片，保留 ${kept} 处人工修订`
      : `已分成 ${chunks.value.length} 片`)
  } finally { busy.value = false }
}
async function save(c) {
  const saved = await saveChunk(id(), c.id, { content: c.content })
  Object.assign(c, saved)
  ElMessage.success('分片已保存')
}
async function disableChunk(c) {
  try {
    await ElMessageBox.confirm(
      '禁用后该分片不再参与问答检索，问答侧不会引用它；原文不会被删除。条款、规则等联动处理后续另行确定。',
      '禁用分片',
      { confirmButtonText: '禁用', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  await deleteChunk(id(), c.id)
  chunks.value = chunks.value.filter(x => x.id !== c.id)
  ElMessage.success('分片已禁用，问答不再引用')
}
async function generate(replace) {
  busy.value = true
  try {
    qas.value = await generateQas(id(), replace)
    ElMessage.success(`问答 ${qas.value.length} 条`)
  } finally { busy.value = false }
}
async function addQa() {
  if (!qaForm.value.question || !qaForm.value.answer) return
  await createQa(id(), qaForm.value)
  qaDlg.value = false
  qaForm.value = { question: '', answer: '' }
  qas.value = await getQas(id())
}
async function removeQa(q) {
  await deleteQa(id(), q.id)
  qas.value = qas.value.filter(x => x.id !== q.id)
}
async function runDecompose() {
  decomposing.value = true
  try {
    const r = await decompose(id())
    rules.value = await getPolicyRules(id())
    policy.value = await getPolicy(id())
    await loadClauses()
    if (r.clauses === 0) {
      ElMessage.warning(r.message || '未识别到条款，请检查编号体例')
    } else {
      ElMessage.success(`拆解完成（${r.mode === 'deepseek' ? 'DeepSeek' : '降级模式'}）：规则草稿 ${r.ruleDrafts} 条`)
    }
    tab.value = 'rules'
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '拆解失败')
  } finally { decomposing.value = false }
}
</script>

<style scoped>
.head { display: flex; justify-content: space-between; gap: 16px; align-items: flex-start; }
.head-side { display: flex; align-items: center; gap: 10px; }
.bar { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin-bottom: 12px; }
.hint { color: #7b8aa0; font-size: 12.5px; }
.block { margin-bottom: 10px; }
.chunk-h { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-size: 13px; }
.path { font-size: 12px; color: #7b8aa0; margin-bottom: 8px; }
.clause-body { padding: 4px 8px 10px; }
.clause-text { white-space: pre-wrap; line-height: 1.8; color: #2b3547; background: #fafbfd;
  border: 1px solid #eef1f6; border-radius: 6px; padding: 10px 12px; max-height: 320px; overflow: auto; }
.clause-sub { display: grid; grid-template-columns: 1fr 1fr; gap: 18px; margin-top: 12px; font-size: 13px; }
.clause-sub .line { margin-top: 6px; color: #3d4d63; line-height: 1.6; }
.ops { margin-top: 8px; }
.q { font-weight: 700; margin-bottom: 6px; }
.a { color: #3d4d63; line-height: 1.7; white-space: pre-wrap; }
</style>
