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
        <el-button v-if="isAdmin" type="danger" plain @click="removePolicy">删除政策</el-button>
      </div>
    </div>

    <el-card v-if="policy.leaseSegment" shadow="never" class="block applicability">
      <template #header>
        <span>适用范围</span>
        <span class="hint" style="margin-left: 8px">
          条线内部再按这些维度判定政策是否在场；留空表示不限。申报单未填对应事实时本政策不入场，并在决策视图标注原因。
        </span>
      </template>
      <div class="appl-row">
        <div class="appl-item">
          <span class="appl-label">适用主体类型</span>
          <el-select v-model="applicability.subjectTypes" multiple clearable style="width: 100%">
            <el-option label="行政事业单位" value="GOVERNMENT_UNIT" />
            <el-option label="集体企业" value="COLLECTIVE_ENTERPRISE" />
          </el-select>
        </div>
        <div class="appl-item">
          <span class="appl-label">适用地域</span>
          <el-select v-model="applicability.jurisdictions" multiple filterable allow-create
                     default-first-option clearable style="width: 100%" placeholder="输入后回车添加，如 南山区" />
        </div>
        <div class="appl-item">
          <span class="appl-label">适用物业范围</span>
          <el-select v-model="applicability.propertyScopes" multiple clearable style="width: 100%">
            <el-option label="政府物业" value="GOVERNMENT_PROPERTY" />
            <el-option label="集体物业" value="COLLECTIVE_PROPERTY" />
          </el-select>
        </div>
      </div>
      <el-button size="small" type="primary" @click="saveApplicability">保存适用范围</el-button>
    </el-card>

    <el-tabs v-model="tab">
      <el-tab-pane label="源文件" name="source">
        <div class="bar">
          <span class="hint">{{ sourceHint }}</span>
          <el-button v-if="source?.hasFile" size="small" @click="downloadSource">下载原文件</el-button>
        </div>
        <iframe v-if="previewKind === 'pdf' && previewUrl" :src="previewUrl" class="source-frame" title="源文件" />
        <img v-else-if="previewKind === 'image' && previewUrl" :src="previewUrl" class="source-image" alt="源文件" />
        <el-empty v-else-if="!policy.sourceText" description="还没有原文" />
        <pre v-else class="source-text">{{ policy.sourceText }}</pre>
      </el-tab-pane>

      <el-tab-pane :label="`分片 ${chunks.length}`" name="chunks">
        <div class="bar">
          <span class="hint">分片只决定问答是否引用这段原文。正文和规则用的是同一条款项，这里不能改字。</span>
          <el-button size="small" :loading="busy" @click="rebuild">重新分片</el-button>
        </div>
        <el-card v-for="c in chunks" :key="c.id" shadow="never" class="block">
          <div class="chunk-h">
            <b>#{{ c.seq }} {{ chunkLabel(c) }}</b>
            <span>
              <el-tag v-if="c.unitType && c.unitType !== 'clause'" size="small" type="info" style="margin-right: 6px">{{ unitLabel(c.unitType) }}</el-tag>
              <el-tag v-if="c.pageNo" size="small" type="info" style="margin-right: 6px">P{{ c.pageNo }}</el-tag>
              {{ c.charCount }} 字
            </span>
          </div>
          <div v-if="c.path" class="path">{{ c.path }}</div>
          <pre class="chunk-text">{{ c.content }}</pre>
          <div class="ops">
            <span class="hint">问答引用</span>
            <el-switch :model-value="c.enabled !== false" @change="citeChunk(c, $event)" />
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

      <el-tab-pane :label="`规则 ${rules.length} / 条款 ${reviewSource.length}`" name="rules">
        <div class="bar">
          <span class="hint">按当前条款项逐条看。有规则的，这一行给出判断标准；没有规则的，这一行说明原因。</span>
          <div>
            <a class="hint" :href="`/api/policies/${id()}/lease-annotation.csv`" style="margin-right:12px">导出标注表</a>
            <el-button size="small" type="primary" :loading="decomposing" @click="runDecompose">发起拆解</el-button>
          </div>
        </div>
        <div v-if="reviewSource.length" class="cov">
          <el-tag :type="reviewFilter === 'all' ? 'primary' : 'info'" effect="plain" class="cov-tag" @click="reviewFilter = 'all'">全部 {{ reviewSource.length }}</el-tag>
          <el-tag :type="reviewFilter === 'rule' ? 'primary' : 'success'" effect="plain" class="cov-tag" @click="reviewFilter = 'rule'">已生成规则 {{ reviewRuleCount }}</el-tag>
          <el-tag :type="reviewFilter === 'gap' ? 'primary' : 'warning'" effect="plain" class="cov-tag" @click="reviewFilter = 'gap'">未生成 {{ reviewGapCount }}</el-tag>
        </div>
        <el-table :data="reviewRows" stripe empty-text="还没有条款项。发起拆解后按条款顺序出现在这里。">
          <el-table-column label="条款" width="130">
            <template #default="{ row }">{{ row.clause_no }} {{ row.item_no || '' }}</template>
          </el-table-column>
          <el-table-column label="原文" min-width="280">
            <template #default="{ row }">
              <div class="review-text">{{ row.item_text || row.content }}</div>
            </template>
          </el-table-column>
          <el-table-column label="结果" width="120">
            <template #default="{ row }">
              <el-tag size="small" :type="row.linked.length ? 'success' : row.intro ? 'info' : 'warning'" effect="plain">
                {{ row.linked.length ? '已生成规则' : row.intro ? '引导句' : roleLabel(row.role) }}
              </el-tag>
              <el-tag v-if="row.pending" size="small" type="warning" effect="plain" style="margin-left: 6px">待审核</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="判断标准 / 未生成原因" min-width="320">
            <template #default="{ row }">
              <div v-if="row.linked.length" class="review-std">
                <div v-for="rule in row.linked" :key="rule.id || rule.code" class="review-rule">
                  <b>{{ rule.name }}</b>
                  <el-tag v-if="rule.ruleKind === 'CONTENT'" size="small" type="info" effect="plain" style="margin-left: 6px">内容核查</el-tag>
                  <span class="hint">{{ rule.code }} · {{ rule.severity }} · {{ { draft: '草稿', published: '已发布', rejected: '已驳回', trial: '试跑' }[rule.status] || rule.status }}</span>
                  <div v-if="row.relation && rule.itemId !== row.item_id" class="hint">{{ row.relation }}</div>
                  <div>判断标准：{{ explainDsl(rule.dsl) || '这条规则没有可展示的判断条件' }}</div>
                </div>
                <div v-if="explainReason(row.roleReason)" class="hint">识别依据：{{ explainReason(row.roleReason) }}</div>
              </div>
              <div v-else class="review-why">
                <div>{{ row.why }}</div>
                <div v-if="row.missingFields && row.missingFields.length" class="hint">涉及字段：{{ row.missingFields.join('、') }}</div>
                <div v-if="explainReason(row.roleReason)" class="hint">识别依据：{{ explainReason(row.roleReason) }}</div>
              </div>
            </template>
          </el-table-column>
        </el-table>
        <div v-if="looseRules.length" class="gap-head">
          <b>还没挂到当前条款项的规则 {{ looseRules.length }}</b>
          <span class="hint">这些规则有判断条件，但条款项编号对不上，单独列在这里。</span>
        </div>
        <el-table v-if="looseRules.length" :data="looseRules" stripe>
          <el-table-column prop="code" label="编号" width="120" />
          <el-table-column prop="name" label="规则" min-width="180" />
          <el-table-column prop="clauseRef" label="依据" width="120" />
          <el-table-column label="判断标准" min-width="280">
            <template #default="{ row }">{{ explainDsl(row.dsl) }}</template>
          </el-table-column>
        </el-table>

        <div v-if="legalRefs.length" class="gap-head">
          <b>外部法律引用 {{ legalRefs.length }}</b>
          <span class="hint">外部引用默认只做提示，不生成规则；已废止法律会标注替代法。</span>
        </div>
        <el-table v-if="legalRefs.length" :data="legalRefs" stripe size="small">
          <el-table-column prop="law_name" label="法律" min-width="180" />
          <el-table-column prop="law_article" label="条号" width="120" />
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'OUTDATED' ? 'danger' : row.status === 'UNRESOLVED' ? 'warning' : 'success'">
                {{ lawStatus(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="note" label="说明" min-width="220" />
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
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createQa, deletePolicy, deleteQa, decompose, downloadPolicySource, generateQas, getChunks,
  getClauseItems, getPolicy, getPolicyRules, getPolicySource, getQas, getRuleCoverage, getRuleReviews, getLegalReferences,
  rebuildChunks, saveChunk, updatePolicy
} from '../api'
import { session } from '../session'

const route = useRoute()
const router = useRouter()
const denied = ref(false)
const policy = ref(null)
const expireDate = ref(null)
const tab = ref(route.query.tab === 'chunks' ? 'chunks' : 'source')
const chunks = ref([])
const source = ref(null)
const previewUrl = ref('')
const previewKind = ref('')
const qas = ref([])
const rules = ref([])
const reviews = ref([])
const clauseItems = ref([])
const coverage = ref(null)
const legalRefs = ref([])
const reviewFilter = ref('all')
const applicability = reactive({ subjectTypes: [], jurisdictions: [], propertyScopes: [] })

function splitCsv(raw) {
  return String(raw || '').split(',').map(s => s.trim()).filter(Boolean)
}
async function saveApplicability() {
  policy.value = await updatePolicy(id(), {
    libraryId: policy.value.libraryId,
    applicableSubjectTypes: applicability.subjectTypes.join(','),
    applicableJurisdictions: applicability.jurisdictions.join(','),
    applicablePropertyScopes: applicability.propertyScopes.join(',')
  })
  ElMessage.success('适用范围已保存')
}
const FIELD_LABEL = {
  property_status: '物业状态', property_coowned: '是否共有', coowner_consent: '共有人同意',
  funding_source: '资金来源', lease_method: '招租方式', lease_term_months: '租期（月）',
  monthly_rent: '月租金', appraised_rent: '评估租金', fiscal_filing_no: '财政备案号',
  appraisal_filing_no: '评估备案号', bid_base_type: '底价依据', bidder_count: '报名人数',
  public_notice_days: '公示天数', original_base_rent: '原招租底价', price_cut_ratio: '单次降价幅度',
  cumulative_price_cut: '累计降价幅度', sublease_clause: '约定不得转租', sublease_occurred: '已发生转租',
  entity_type: '单位类型', property_use: '物业用途', nonpublic_reason: '非公开理由',
  nonpublic_lawfulness: '非公开合法性', city_approval_no: '政府同意文号',
  supervisor_approval_no: '主管部门批复', rent_adjust_clause: '约定年度调租',
  extension_months: '延续期限（月）', deposit_amount: '押金', rent_arrears: '欠租',
  days_to_expiry: '距到期天数', internal_decision_done: '内部决策',
  internal_decision_no: '内部决策文号', platform_type: '交易平台'
}
const OP_LABEL = { eq: '等于', neq: '不等于', gt: '大于', gte: '不低于', lt: '小于', lte: '不超过', lt_field: '低于', in: '属于' }
const VALUE_LABEL = {
  SEIZED: '已查封', DANGEROUS: '危险建筑', DISPUTE: '权属纠纷', OFFICE: '办公用房',
  PUBLIC: '公开招租', NON_PUBLIC: '非公开招租', FISCAL_RENTED: '财政资金租入',
  LAWFUL: '合法', UNLAWFUL: '不合法', UNVERIFIED: '材料待补', APPRAISAL: '评估价',
  NORMAL: '正常', '': '空'
}
function explainValue(op, value) {
  if (op === 'lt_field') return FIELD_LABEL[value] || value
  if (Array.isArray(value)) return value.map(v => VALUE_LABEL[v] ?? v).join('、')
  if (value === true) return '是'
  if (value === false) return '否'
  if (value === '') return '空'
  return VALUE_LABEL[value] ?? value
}
function explainReason(reason) {
  if (!reason) return ''
  const roleName = code => ROLE_LABEL[code] || code
  if (reason.startsWith('本节点信号：')) return `正文里识别出「${roleName(reason.slice('本节点信号：'.length))}」`
  const inherited = reason.match(/的 ([A-Z_]+)$/)
  if (reason.startsWith('无自身情态，继承同条列举引导') && inherited) {
    return `这一项自己没有应当、不得、可以，沿用同条开头的「${roleName(inherited[1])}」`
  }
  if (reason.startsWith('无自身情态，继承父节点') && inherited) {
    return `这一项自己没有应当、不得、可以，沿用上一级的「${roleName(inherited[1])}」`
  }
  if (reason.includes('不继承')) return '上一级的角色不能沿用，这一项自己也没有规范用语。'
  if (reason === '短标题，无规范情态') return '这是短标题，没有应当、不得、可以。'
  if (reason === '无角色信号，不默认成义务') return '没有识别出应当、不得、可以，所以不当成义务。'
  return reason
}
function explainDsl(dsl) {
  if (!dsl) return ''
  try {
    const conds = typeof dsl === 'string' ? JSON.parse(dsl) : dsl
    if (!Array.isArray(conds) || !conds.length) return typeof dsl === 'string' ? dsl : ''
    return conds.map(c => {
      if (c.field === 'declaration_material' && c.op === 'stated') {
        return `材料「${c.value}」应当写明：${c.content}`
      }
      if (c.field === 'declaration_material' && c.op === 'submitted') {
        return `应当提交材料「${c.value}」`
      }
      return `${FIELD_LABEL[c.field] || c.field}${OP_LABEL[c.op] || c.op}${explainValue(c.op, c.value)}`
    }).join('，并且')
  } catch {
    return typeof dsl === 'string' ? dsl : ''
  }
}
const rulesByItem = computed(() => {
  const map = new Map()
  for (const rule of rules.value || []) {
    if (rule.itemId == null) continue
    const list = map.get(rule.itemId) || []
    list.push(rule)
    map.set(rule.itemId, list)
  }
  return map
})
const WHY_BY_ROLE = {
  NARRATIVE: '这是标题或过渡句，没有应当、不得、可以，不生成规则。',
  DEFINITION: '这是定义或原则，只说明概念，不构成可以判定申报对错的条件。',
  PROCEDURE: '这是办理程序，当前没有对应的申报事实，不生成命中规则。',
  PERMISSION: '这是可以或例外情形，不能直接当成一条违规规则。',
  SCOPE: '这是适用范围，用来判断这份政策是否适用，不单独生成违规规则。',
  UNRESOLVED: '没有识别出应当、不得、可以，所以没有生成规则。',
  OPEN_LIST: '这是开放列举，无法穷尽成一条规则。',
  CONDITION: '这是适用条件，没有单独挂上可执行规则。',
  VIOLATION: '正文有禁止或不得，但规则目录没有覆盖这一项，所以没有判断标准。',
  OBLIGATION: '正文有应当或必须，但规则目录没有覆盖这一项，所以没有判断标准。'
}
function articleOf(text) {
  const matched = /第\s*[一二三四五六七八九十百零〇两\d０-９]+\s*条/.exec(text || '')
  return matched ? matched[0].replace(/\s+/g, '') : ''
}
function normNo(value) {
  return (value || '').replace(/\s+/g, '')
}
const coverageByItem = computed(() => {
  const map = new Map()
  for (const row of coverage.value?.rows || []) {
    if (row.item_id != null && !map.has(row.item_id)) map.set(row.item_id, row)
  }
  return map
})
const clauseNoById = computed(() => {
  const map = new Map()
  for (const row of coverage.value?.rows || []) {
    if (row.clause_id != null && row.clause_no && !map.has(row.clause_id)) map.set(row.clause_id, row.clause_no)
  }
  for (const chunk of chunks.value || []) {
    if (chunk.clauseId == null || map.has(chunk.clauseId)) continue
    const no = articleOf(chunk.heading) || articleOf(chunk.content)
    if (no) map.set(chunk.clauseId, no)
  }
  return map
})
function coverageFor(item) {
  const direct = coverageByItem.value.get(item.id)
  if (direct) return direct
  const no = normNo(item.itemNo)
  return (coverage.value?.rows || []).find(row => row.clause_id === item.clauseId && normNo(row.item_no) === no) || null
}
function parseMissingFields(raw) {
  if (!raw) return []
  try {
    const v = typeof raw === 'string' ? JSON.parse(raw) : raw
    return Array.isArray(v) ? v.filter(x => x != null && x !== '') : []
  } catch {
    return []
  }
}
function reviewFromItem(item) {
  const cov = coverageFor(item)
  const linked = rulesByItem.value.get(item.id) || []
  let relation = ''
  for (const review of reviews.value || []) {
    if (review.decisionType !== 'add_basis' || review.itemId !== item.id) continue
    const ruleId = review.publishedRuleId || review.draftRuleId
    const rule = (rules.value || []).find(itemRule => itemRule.id === ruleId)
    if (rule && !linked.some(itemRule => itemRule.id === rule.id)) linked.push(rule)
    relation = rule?.clauseRef ? `与${rule.clauseRef}同一规则` : '与另一条款同一规则'
  }
  const pending = (reviews.value || []).some(review => review.status === 'pending' && (
    review.itemId === item.id || review.otherItemId === item.id
    || linked.some(rule => rule.id === review.publishedRuleId || rule.id === review.draftRuleId || rule.id === review.otherRuleId)
  ))
  return {
    item_id: item.id,
    clause_no: clauseNoById.value.get(item.clauseId) || cov?.clause_no || '',
    item_no: item.itemNo || '',
    item_text: item.itemText || '',
    role: item.role,
    roleReason: item.roleReason || '',
    linked,
    relation,
    pending,
    intro: cov?.reason_code === 'intro',
    missingFields: parseMissingFields(cov?.missing_fields),
    why: (cov && (cov.reason_detail || reasonLabel(cov.reason_code)))
      || WHY_BY_ROLE[item.role]
      || '这一项没有挂上规则。'
  }
}
function reviewFromCoverage(row) {
  return {
    ...row,
    role: row.role,
    roleReason: '',
    item_text: row.item_text || row.content,
    linked: rulesByItem.value.get(row.item_id) || [],
    intro: row.reason_code === 'intro',
    missingFields: parseMissingFields(row.missing_fields),
    why: row.reason_detail || reasonLabel(row.reason_code)
  }
}
const reviewSource = computed(() => {
  if (clauseItems.value.length) return clauseItems.value.map(reviewFromItem)
  return (coverage.value?.rows || []).map(reviewFromCoverage)
})
const reviewRuleCount = computed(() => reviewSource.value.filter(row => row.linked.length).length)
const reviewGapCount = computed(() => reviewSource.value.filter(row => !row.linked.length).length)
const reviewRows = computed(() => reviewSource.value.filter(row => {
  if (reviewFilter.value === 'rule') return row.linked.length > 0
  if (reviewFilter.value === 'gap') return !row.linked.length
  return true
}))
const looseRules = computed(() => {
  const attached = new Set()
  for (const row of reviewSource.value) {
    for (const rule of row.linked) attached.add(rule.id)
  }
  return (rules.value || []).filter(rule => rule.id != null && !attached.has(rule.id))
})
const REASON_LABEL = {
  definitional: '定义性', procedure: '程序性', aggregate: '需聚合',
  missing_field: '缺字段', invalid_dsl: '条件被拦', evidence_mismatch: '依据不符',
  permission_not_covered: '合法情形', permission_covered: '例外覆盖',
  open_list: '开放列举', duplicate_rule: '重复', checklist: '核查清单',
  manual: '人工判断', not_applicable: '不适用', pending_annotation: '待标注',
  gate: '适用性判断', unsupported: '未映射', system_error: '系统失败', missing_fact: '缺少事实',
  missing_reference: '引用未解析', cross_document_compare: '跨文档比较',
  forbidden_content: '禁止性内容', missing_document_kind: '缺文件种类', intro: '引导句'
}
const ROLE_LABEL = {
  PERMISSION: '合法情形', VIOLATION: '违规', OBLIGATION: '义务', CONDITION: '条件',
  PROCEDURE: '程序', DEFINITION: '定义', OPEN_LIST: '开放列举',
  NARRATIVE: '标题', SCOPE: '适用范围', UNRESOLVED: '未识别'
}
const DISPOSITION_LABEL = {
  RULE: '规则', PREDICATE: '例外覆盖', CHECKLIST: '核查清单', MANUAL: '人工判断',
  GATE: '适用性', NOT_APPLICABLE: '不适用', PENDING_ANNOTATION: '待标注', UNSUPPORTED: '未映射'
}
const TYPE_LABEL = { duty: '义务', forbid: '禁止', procedure: '程序', authorize: '授权' }
const reasonLabel = (k) => REASON_LABEL[k] || k || '—'
const typeLabel = (k) => TYPE_LABEL[k] || k || '—'
const roleLabel = (k) => ROLE_LABEL[k] || k || '—'
const dispositionLabel = (k) => DISPOSITION_LABEL[k] || k || 'UNSUPPORTED'
const dispTag = (k) => k === 'UNSUPPORTED' ? 'danger'
  : k === 'PENDING_ANNOTATION' ? 'warning'
  : k === 'CHECKLIST' || k === 'NOT_APPLICABLE' || k === 'GATE' ? 'info'
  : k === 'MANUAL' ? 'warning' : 'success'
const lawStatus = (s) => ({ OUTDATED: '已废止', UNRESOLVED: '未入库', RESOLVED: '有效' }[s] || s)
const busy = ref(false)
const decomposing = ref(false)
const qaDlg = ref(false)
const qaForm = ref({ question: '', answer: '' })
const isAdmin = computed(() => session.user?.roleCode === 'admin')

const id = () => route.params.id

const UNIT_LABEL = { chapter: '章', section: '节', table: '表格', preamble: '前言', paragraph: '段落', clause: '条款' }
function unitLabel(t) {
  return UNIT_LABEL[t] || t
}
const ROLE_CODE = /\s+(PERMISSION|VIOLATION|OBLIGATION|CONDITION|PROCEDURE|DEFINITION|OPEN_LIST|SCOPE|NARRATIVE|UNRESOLVED)\s*$/

function visibleHeading(heading) {
  return (heading || '').replace(ROLE_CODE, '').trim()
}

// 整条被拆成多段时才显示“第n部分”。条内项只显示条号和项号。
function chunkLabel(c) {
  const heading = visibleHeading(c.heading)
  if (c.unitType && c.unitType !== 'clause') {
    return heading ? `${unitLabel(c.unitType)} · ${heading}` : unitLabel(c.unitType)
  }
  const article = /第\s*[一二三四五六七八九十百零〇两\d０-９]+\s*条/.exec(heading)
  if (article && c.partNo) {
    const theme = /第\s*[一二三四五六七八九十百零〇两\d０-９]+\s*条\s*[（(]([^）)]+)[）)]/.exec(heading)
    return theme ? `${article[0]} · 第${c.partNo}部分 · ${theme[1]}` : `${article[0]} · 第${c.partNo}部分`
  }
  return heading || '分片'
}

const SOURCE_LABEL = { paste: '粘贴全文', pdf: 'PDF', docx: 'Word', doc: 'Word 97-2003', rtf: 'RTF', md: 'Markdown', txt: '文本', image: '图片', ocr: 'OCR' }

const sourceHint = ref('正在读取源文件')

function describeSource(meta, text) {
  if (!meta?.hasFile) {
    return text ? '由粘贴全文入库，下面是保存的原文。' : '还没有原文。'
  }
  const kind = SOURCE_LABEL[meta.sourceType] || meta.sourceType || '文件'
  const parts = [meta.originalName || '未命名文件', kind]
  if (meta.sizeBytes) parts.push(formatSize(meta.sizeBytes))
  if (meta.pageCount) parts.push(`${meta.pageCount} 页`)
  if (visualKind(meta)) return `原文件：${parts.join(' · ')}`
  return `原文件：${parts.join(' · ')}。下面是入库时解析出的正文。`
}

function visualKind(meta) {
  const mime = meta?.mimeType || ''
  if (meta?.sourceType === 'pdf' || mime.includes('pdf')) return 'pdf'
  if (meta?.sourceType === 'image' || mime.startsWith('image/')) return 'image'
  return ''
}

function formatSize(n) {
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  return `${(n / 1024 / 1024).toFixed(1)} MB`
}

function clearPreview() {
  if (previewUrl.value) URL.revokeObjectURL(previewUrl.value)
  previewUrl.value = ''
  previewKind.value = ''
}

async function loadSource() {
  clearPreview()
  source.value = await getPolicySource(id())
  sourceHint.value = describeSource(source.value, policy.value?.sourceText)
  const kind = visualKind(source.value)
  if (!source.value?.hasFile || !kind) return
  const blob = await downloadPolicySource(id())
  previewUrl.value = URL.createObjectURL(blob)
  previewKind.value = kind
}

async function downloadSource() {
  const owned = !previewUrl.value
  const href = previewUrl.value || URL.createObjectURL(await downloadPolicySource(id()))
  const a = document.createElement('a')
  a.href = href
  a.download = source.value?.originalName || 'source'
  a.click()
  if (owned) URL.revokeObjectURL(href)
}

onMounted(load)
onUnmounted(clearPreview)
async function load() {
  denied.value = false
  policy.value = await getPolicy(id())
  if (!session.libraryIds.map(Number).includes(Number(policy.value.libraryId))) {
    denied.value = true
    policy.value = null
    return
  }
  expireDate.value = policy.value.expireDate
  applicability.subjectTypes = splitCsv(policy.value.applicableSubjectTypes)
  applicability.jurisdictions = splitCsv(policy.value.applicableJurisdictions)
  applicability.propertyScopes = splitCsv(policy.value.applicablePropertyScopes)
  chunks.value = await getChunks(id())
  qas.value = await getQas(id())
  rules.value = await getPolicyRules(id())
  reviews.value = await getRuleReviews(id(), 'all')
  clauseItems.value = await getClauseItems(id())
  coverage.value = await getRuleCoverage(id())
  legalRefs.value = await getLegalReferences(id())
  await loadSource()
}
async function saveExpire() {
  policy.value = await updatePolicy(id(), { expireDate: expireDate.value, libraryId: policy.value.libraryId })
  ElMessage.success(policy.value.validity === 'expired' ? '已标为过期政策' : '已标为有效政策')
}
async function removePolicy() {
  const title = policy.value?.title || ''
  const expected = title.trim()
  try {
    await ElMessageBox.prompt(
      `删除后原文、条款、分片、问答、向量和原文件都会永久删除，且无法恢复。请输入政策标题「${title}」确认。`,
      '删除政策',
      {
        confirmButtonText: '永久删除',
        cancelButtonText: '取消',
        type: 'warning',
        inputPlaceholder: title,
        inputValidator: v => (v || '').trim() === expected || '标题不匹配，未执行删除'
      }
    )
  } catch {
    return
  }
  try {
    await deletePolicy(id())
    ElMessage.success(`已删除《${title}》`)
    router.push('/policies')
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '删除失败')
  }
}
async function rebuild() {
  try {
    await ElMessageBox.confirm('重新分片会按原文重算结构，分片文字与条款项保持一致。', '重新分片')
  } catch { return }
  busy.value = true
  try {
    chunks.value = await rebuildChunks(id())
    ElMessage.success(`已分成 ${chunks.value.length} 片`)
  } finally { busy.value = false }
}
async function citeChunk(c, cited) {
  const saved = await saveChunk(id(), c.id, { enabled: cited })
  Object.assign(c, saved)
  ElMessage.success(cited ? '问答会引用这段' : '问答不再引用这段')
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
  reviews.value = await getRuleReviews(id(), 'all')
  coverage.value = await getRuleCoverage(id())
    legalRefs.value = await getLegalReferences(id())
    policy.value = await getPolicy(id())
    if (r.clauses === 0) {
      ElMessage.warning(r.message || '未识别到条款，请检查编号体例')
    } else {
      const mode = r.mode === 'deepseek' ? 'DeepSeek' : '降级模式'
      ElMessage.success(`${mode}拆解完成：规则 ${r.ruleDrafts} 条，未生成 ${r.gaps ?? 0} 条（${r.message || ''}）`)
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
.appl-row { display: flex; flex-wrap: wrap; gap: 12px; margin-bottom: 10px; }
.appl-item { flex: 1; min-width: 220px; }
.appl-label { display: block; font-size: 12.5px; color: #5d6f88; margin-bottom: 4px; }
.chunk-h { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-size: 13px; }
.path { font-size: 12px; color: #7b8aa0; margin-bottom: 8px; }
.source-text { white-space: pre-wrap; line-height: 1.8; color: #2b3547; background: #fafbfd;
  border: 1px solid #eef1f6; border-radius: 6px; padding: 14px 16px; max-height: 640px; overflow: auto;
  font-family: inherit; margin: 0; }
.source-frame { width: 100%; height: 720px; border: 1px solid #eef1f6; border-radius: 6px; background: #fff; }
.source-image { max-width: 100%; border: 1px solid #eef1f6; border-radius: 6px; }
.ops { margin-top: 8px; }
.q { font-weight: 700; margin-bottom: 6px; }
.a { color: #3d4d63; line-height: 1.7; white-space: pre-wrap; }
.cov { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.cov-tag { cursor: pointer; }
.review-text { color: #3d4d63; line-height: 1.6; display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.review-rule { margin-bottom: 8px; }
.review-rule b { display: block; }
.chunk-text { white-space: pre-wrap; line-height: 1.7; color: #2b3547; background: #fafbfd;
  border: 1px solid #eef1f6; border-radius: 6px; padding: 10px 12px; margin: 0 0 8px; }
.gap-head { display: flex; align-items: baseline; gap: 10px; margin: 22px 0 10px; }
.gap-detail { padding: 8px 14px; }
.gap-content { color: #3d4d63; line-height: 1.8; white-space: pre-wrap; }
.gap-dsl { margin-top: 6px; color: #b26a00; font-family: Consolas, monospace; font-size: 12px; }
</style>
