<template>
  <div class="dv" v-if="view">
    <div class="dv-meta">
      <span v-if="view.leaseSegment">条线：<b>{{ segmentLabel }}</b></span>
      <span>路径：<b>{{ pathLabel }}</b></span>
      <span class="dv-policies">
        在场政策：<b v-if="!policyRows.length">—</b>
        <template v-for="p in policyRows" :key="p.id">
          <span class="dv-policy"><b>{{ p.name }}</b></span>
          <span v-for="(ev, i) in p.evidence" :key="i" class="dv-evidence">
            {{ ev.matchedParty }}（{{ roleLabel(ev.matchedPartyRole) }}）命中字号「{{ ev.ownerCompanyKey || ev.ownerCompany }}」
          </span>
        </template>
      </span>
    </div>
    <div class="dv-hits">
      <div class="dv-hits-h" :class="{ none: !hitRules.length }">
        命中规则 · {{ hitRules.length }} 条
      </div>
      <div v-for="r in hitRules" :key="r.code" class="dv-rule">
        <div class="dv-rule-h" :class="{ clickable: (r.evidence || []).length }" @click="toggleHit(r.code)">
          <el-tag :type="sevTag(r.severity)" size="small">{{ r.severity }}</el-tag>
          <b>{{ r.code }}</b>
          <span>{{ r.name }}</span>
          <span v-if="r.policyId" class="hint">政策 #{{ r.policyId }}</span>
          <span v-if="r.clauseRef" class="hint">{{ r.clauseRef }}</span>
          <span v-if="(r.evidence || []).length" class="dv-arrow">{{ hitOpen === r.code ? '▾' : '▸' }}</span>
        </div>
        <div v-if="includedRules(r.code).length" class="dv-included">
          包含规则：
          <span v-for="m in includedRules(r.code)" :key="m.code" class="dv-included-item">
            {{ m.code }} {{ m.name }}（{{ m.severity }}）· 已并入
          </span>
        </div>
        <div v-if="r.checkHint" class="dv-checkhint">核查提示：{{ r.checkHint }}</div>
        <div v-if="hitOpen === r.code && (r.evidence || []).length" class="dv-ev">
          <div class="dv-ev-h">命中依据（申报单取值满足全部条件即命中）</div>
          <div v-for="(e, j) in r.evidence" :key="j" class="dv-ev-row">
            <span class="dv-ev-check">✓</span>
            <span>{{ e.label }}：{{ e.actual }}</span>
            <span class="dv-ev-req">要求 {{ e.opLabel }} {{ e.expected }}</span>
          </div>
        </div>
      </div>
      <div v-if="!hitRules.length" class="dv-none">本单没有命中规则</div>
    </div>
    <div v-if="advisories.length" class="dv-advisories">
      <div class="dv-adv-h">黄灯 · 待人工核查 · {{ advisories.length }} 条</div>
      <div v-for="a in advisories" :key="a.code" class="dv-adv-row">
        <div class="dv-rule-h">
          <el-tag type="warning" size="small">黄</el-tag>
          <b>{{ a.code }}</b>
          <span>{{ a.name }}</span>
          <span v-if="a.policyId" class="hint">政策 #{{ a.policyId }}</span>
          <span v-if="a.clauseRef" class="hint">{{ a.clauseRef }}</span>
        </div>
        <div class="dv-adv-hint">核查提示：{{ a.checkHint }}</div>
        <div v-if="(a.missing || []).length" class="dv-missing">未抽取字段：{{ missingLabels(a.missing) }}</div>
      </div>
    </div>
    <div class="dv-steps">
      <button v-for="p in view.points" :key="p.code" type="button" class="dv-step"
              :class="['dv-' + p.status.toLowerCase(), { on: open === p.code }]"
              :title="`${p.name}：${pointText(p)}`"
              @click="open = open === p.code ? null : p.code">
        <span class="dv-dot">{{ icon(p.status) }}</span>
        <span class="dv-name">{{ p.name }}</span>
      </button>
    </div>
    <div v-if="openPoint" class="dv-detail">
      <div class="dv-detail-h">
        <b>{{ openPoint.name }}</b>
        <el-tag size="small" :type="pointTag(openPoint)">{{ pointText(openPoint) }}</el-tag>
        <span v-if="openPoint.status === 'NOT_APPLICABLE'" class="hint">
          原因：{{ reasonLabel(openPoint.reason) }}
        </span>
      </div>
      <div v-if="!openPoint.rules.length" class="dv-none">
        {{ openPoint.status === 'NO_RULE' ? '这一关下没有在场政策的规则，如实呈现。' : '这一关不适用于本次申报。' }}
      </div>
      <div v-for="r in openPoint.rules" :key="r.code" class="dv-rule">
        <div class="dv-rule-h" :class="{ clickable: r.hit && (r.evidence || []).length }" @click="r.hit && toggleHit(r.code)">
          <el-tag :type="sevTag(r.severity)" size="small">{{ r.severity }}</el-tag>
          <b>{{ r.code }}</b>
          <span>{{ r.name }}</span>
          <span v-if="r.policyId" class="hint">政策 #{{ r.policyId }}</span>
          <span v-if="r.clauseRef" class="hint">{{ r.clauseRef }}</span>
          <span class="dv-verdict" :class="{ hit: r.hit, miss: !r.hit && r.advisory }">
            {{ r.hit ? '命中' : r.advisory ? '待人工核查' : '未命中' }}
          </span>
          <span v-if="r.hit && (r.evidence || []).length" class="dv-arrow">{{ hitOpen === r.code ? '▾' : '▸' }}</span>
        </div>
        <div v-if="includedRules(r.code).length" class="dv-included">
          包含规则：
          <span v-for="m in includedRules(r.code)" :key="m.code" class="dv-included-item">
            {{ m.code }} {{ m.name }}（{{ m.severity }}）· 已并入
          </span>
        </div>
        <div v-if="r.checkHint" class="dv-checkhint">核查提示：{{ r.checkHint }}</div>
        <div v-if="hitOpen === r.code && r.hit && (r.evidence || []).length" class="dv-ev">
          <div class="dv-ev-h">命中依据（申报单取值满足全部条件即命中）</div>
          <div v-for="(e, j) in r.evidence" :key="j" class="dv-ev-row">
            <span class="dv-ev-check">✓</span>
            <span>{{ e.label }}：{{ e.actual }}</span>
            <span class="dv-ev-req">要求 {{ e.opLabel }} {{ e.expected }}</span>
          </div>
        </div>
        <div v-if="(r.missing || []).length" class="dv-missing">
          {{ r.advisory ? '未抽取字段：' : '缺字段：' }}{{ missingLabels(r.missing) }}
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { getRules } from '../api'
import { FIELD_LABEL } from '../ruleDsl'

const props = defineProps({ view: { type: Object, default: null } })
const open = ref(null)
const hitOpen = ref(null)
const allRules = ref([])

onMounted(async () => {
  try {
    allRules.value = await getRules()
  } catch {
    allRules.value = []
  }
})

const includedByCode = computed(() => {
  const byId = new Map(allRules.value.filter(r => r.id != null).map(r => [r.id, r]))
  const out = new Map()
  for (const rule of allRules.value) {
    if (rule.mergedInto == null) continue
    const parent = byId.get(rule.mergedInto)
    if (!parent || !parent.code) continue
    if (!out.has(parent.code)) out.set(parent.code, [])
    out.get(parent.code).push(rule)
  }
  return out
})

function includedRules(code) {
  return includedByCode.value.get(code) || []
}

function toggleHit(code) {
  hitOpen.value = hitOpen.value === code ? null : code
}

const dvPaths = {
  PLATFORM_REQUIRED: '应上平台',
  OFF_PLATFORM_AGREEMENT: '协议路径',
  DIRECT_SINGLE_SOURCE: '平台内单一来源',
  AFTER_SOLICITATION: '征集后成交',
  SINGLE_BID_AGREEMENT: '单一报价协议',
  UNKNOWN: '无法判定'
}
const dvRoles = { LESSOR: '出租方', LESSEE: '承租方', THIRD: '第三方' }

const policyRows = computed(() => props.view?.policies || [])
const segmentLabel = computed(() =>
  ({ GOVERNMENT: '政府物业租赁', COLLECTIVE: '集体物业租赁' })[props.view?.leaseSegment] || '—')
const pathLabel = computed(() => dvPaths[props.view?.path] || props.view?.path || '—')
const hitRules = computed(() => (props.view?.points || [])
  .flatMap(p => p.rules || []).filter(r => r.hit))
const advisories = computed(() => props.view?.advisories || [])
const openPoint = computed(() => (props.view?.points || []).find(p => p.code === open.value))

function missingLabels(fields) {
  return (fields || []).map(f => FIELD_LABEL[f] || f).join('、')
}

function roleLabel(role) {
  return dvRoles[role] || role || '当事人'
}

function icon(status) {
  return { HIT: '●', PASS: '✓', ADVISORY: '!', UNDETERMINED: '？', NO_RULE: '○', NOT_APPLICABLE: '—' }[status] || '·'
}
function pointText(p) {
  return { HIT: '命中', PASS: '通过', ADVISORY: '待人工核查', UNDETERMINED: '待补字段', NO_RULE: '无在场规则', NOT_APPLICABLE: '不适用' }[p.status] || p.status
}
function pointTag(p) {
  if (p.status === 'HIT') return p.rules.some(r => r.severity === '红') ? 'danger' : 'warning'
  if (p.status === 'ADVISORY') return 'warning'
  if (p.status === 'PASS') return 'success'
  return 'info'
}
function sevTag(sev) {
  return sev === '红' ? 'danger' : sev === '蓝' ? 'info' : 'warning'
}
function reasonLabel(reason) {
  return { path: '路径', role: '角色', document_type: '文档类型', bid_base_type: '定价方式' }[reason] || reason
}
</script>

<style scoped>
.dv { margin-top: 10px; border-top: 1px solid #eef1f6; padding-top: 8px; }
.dv-meta { display: flex; flex-wrap: wrap; gap: 14px; font-size: 12.5px; color: #5d6f88; margin-bottom: 8px; }
.dv-meta b { color: #3d4d63; }
.dv-policies { display: inline-flex; flex-wrap: wrap; gap: 4px 10px; align-items: baseline; }
.dv-policy:not(:first-child)::before { content: '、'; color: #8b97a8; margin-right: 6px; }
.dv-evidence { font-size: 12px; color: #1e4e8c; background: #eef4fb; border-radius: 4px; padding: 1px 6px; margin-left: 4px; }


.dv-hits { background: #fdf6f5; border: 1px solid #f0d9d5; border-radius: 8px; padding: 8px 10px; margin-bottom: 10px; }
.dv-hits-h { font-size: 12.5px; font-weight: 700; color: #b4321f; margin-bottom: 4px; }
.dv-hits-h.none { color: #1E9E6A; }
.dv-advisories { background: #fffaf2; border: 1px solid #f3d19e; border-radius: 8px; padding: 8px 10px; margin-bottom: 10px; }
.dv-adv-h { font-size: 12.5px; font-weight: 700; color: #b7791f; margin-bottom: 4px; }
.dv-adv-row { padding: 5px 0; border-top: 1px dashed #f0dfc0; font-size: 13px; }
.dv-adv-row:first-of-type { border-top: none; }
.dv-adv-hint { margin-top: 3px; font-size: 12px; color: #8a6d3b; }
.dv-none { margin-top: 4px; font-size: 12px; color: #5d6f88; }
.dv-steps { display: flex; flex-wrap: wrap; gap: 6px; }
.dv-step { display: inline-flex; align-items: center; gap: 5px; border: 1px solid #e1e9f5; background: #fff;
  border-radius: 999px; padding: 3px 10px; font-size: 12px; color: #46566d; cursor: pointer; }
.dv-step:hover { background: #f2f6fb; }
.dv-step.on { border-color: #1e4e8c; color: #1e4e8c; font-weight: 700; }
.dv-step.dv-hit { border-color: #f0b7b1; color: #b4321f; }
.dv-step.dv-advisory { border-color: #f3d19e; color: #b7791f; }
.dv-step.dv-pass { border-color: #bfe6d2; color: #1E9E6A; }
.dv-step.dv-undetermined { border-style: dashed; color: #8a94a6; }
.dv-step.dv-no_rule { border-style: dotted; color: #8a94a6; background: #fafbfd; }
.dv-step.dv-not_applicable { color: #b0b8c4; background: #f6f8fb; text-decoration: line-through; }
.dv-dot { font-size: 11px; }
.dv-detail { margin-top: 8px; border: 1px solid #e6edf7; background: #f8fbff; border-radius: 8px; padding: 10px 12px; }
.dv-detail-h { display: flex; align-items: center; gap: 8px; margin-bottom: 6px; }
.dv-rule { padding: 7px 0; border-top: 1px dashed #e1e9f5; font-size: 13px; }
.dv-rule:first-of-type { border-top: none; }
.dv-rule-h { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.dv-verdict { margin-left: auto; font-size: 12px; }
.dv-verdict.hit { color: #c0392b; font-weight: 700; }
.dv-verdict.miss { color: #b7791f; }
.dv-missing { margin-top: 2px; font-size: 12px; color: #5d6f88; }
.dv-included { margin-top: 4px; font-size: 12px; color: #8a6d3b; background: #fffaf2; border-left: 3px solid #e6a23c; border-radius: 4px; padding: 4px 8px; line-height: 1.6; }
.dv-included-item { margin-left: 6px; }
.dv-checkhint { margin-top: 4px; font-size: 12px; color: #1e4e8c; background: #eef4fb; border-left: 3px solid #1e4e8c; border-radius: 4px; padding: 4px 8px; line-height: 1.6; }
.dv-rule-h.clickable { cursor: pointer; }
.dv-arrow { font-size: 11px; color: #b4321f; }
.dv-ev { margin-top: 4px; background: #fff; border: 1px solid #f0d9d5; border-radius: 6px; padding: 6px 10px; }
.dv-ev-h { font-size: 12px; color: #8a94a6; margin-bottom: 3px; }
.dv-ev-row { display: flex; align-items: baseline; gap: 8px; font-size: 12.5px; padding: 1px 0; }
.dv-ev-check { color: #1E9E6A; font-weight: 700; }
.dv-ev-req { margin-left: auto; font-size: 12px; color: #5d6f88; }
.hint { font-size: 12px; color: #8b97a8; }
</style>
