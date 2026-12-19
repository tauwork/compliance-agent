<template>
  <div class="dv" v-if="view">
    <div class="dv-meta">
      <span v-if="view.leaseSegment">条线：<b>{{ segmentLabel }}</b></span>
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

    <div v-if="overlayAnomalies.length" class="dv-overlay-anomalies">
      <el-tag v-for="o in overlayAnomalies" :key="ruleKey(o)" type="warning" size="small">
        {{ overlayText(o) }}
      </el-tag>
    </div>

    <div v-if="redHits.length" class="dv-hits">
      <div class="dv-hits-h">
        红灯 · 明确命中 · {{ redHits.length }} 条
      </div>
      <div v-for="r in redHits" :key="ruleKey(r)" class="dv-rule">
        <el-popover :disabled="!hasDetail(r)" trigger="hover" placement="top-start" :fallback-placements="['bottom-start', 'top-start', 'bottom', 'top']" :width="680" :popper-options="clausePopperOptions" :show-after="150" popper-class="clause-source-popper">
          <template #reference>
            <div class="dv-rule-h" :class="{ clickable: (r.evidence || []).length }" @click="toggleHit(r.code)">
              <el-tag type="danger" size="small">红</el-tag>
              <b>{{ r.code }}</b>
              <span>{{ r.name }}</span>
              <span v-if="(r.evidence || []).length" class="dv-arrow">{{ hitOpen === r.code ? '▾' : '▸' }}</span>
            </div>
          </template>
          <div v-if="hasDetail(r)" class="clause-source-body">
            <div v-if="violationOf(r)" class="dv-violation">
              <div class="dv-violation-title">违规内容</div>
              <blockquote v-for="(q, qi) in violationOf(r).quotes" :key="qi" class="dv-violation-quote">
                <span class="dv-violation-label">合同原文</span>{{ q }}
              </blockquote>
              <div v-if="violationOf(r).reason" class="dv-violation-reason">{{ violationOf(r).reason }}</div>
            </div>
            <RuleSourceList v-if="sourcesFor(r).length" :sources="sourcesFor(r)" title="条款依据" />
          </div>
        </el-popover>
        <div v-if="showBaseline(r)" class="dv-baseline">{{ baselineText(r) }}</div>
        <div v-if="r.overlays?.length" class="dv-overlay-tags">
          <el-tag v-for="o in r.overlays" :key="ruleKey(o)" type="warning" size="small">
            {{ overlayText(o) }}
          </el-tag>
        </div>
        <div v-if="includedRules(r.code).length" class="dv-included">
          包含规则：
          <span v-for="m in includedRules(r.code)" :key="m.code" class="dv-included-item">
            {{ m.code }} {{ m.name }}（{{ m.reviewRequired ? '需人工复核' : '确定违规' }}）· 已并入
          </span>
        </div>
        <div v-if="hitOpen === r.code && (r.evidence || []).length" class="dv-ev">
          <div class="dv-ev-h">命中依据（申报单取值满足全部条件即命中）</div>
          <div v-for="(e, j) in r.evidence" :key="j" class="dv-ev-row">
            <span class="dv-ev-check">✓</span>
            <span>{{ e.label }}：{{ e.actual }}</span>
            <span class="dv-ev-req">要求 {{ e.opLabel }} {{ e.expected }}</span>
          </div>
        </div>
      </div>
    </div>

    <div v-if="yellowItems.length" class="dv-advisories">
      <div class="dv-adv-h">黄灯 · 待人工核查 · {{ yellowItems.length }} 条</div>
      <div v-for="a in yellowItems" :key="ruleKey(a) + '-' + (a.reason || '')" class="dv-adv-row">
        <el-popover :disabled="!hasDetail(a)" trigger="hover" placement="top-start" :fallback-placements="['bottom-start', 'top-start', 'bottom', 'top']" :width="680" :popper-options="clausePopperOptions" :show-after="150" popper-class="clause-source-popper">
          <template #reference>
            <div class="dv-rule-h" :class="{ clickable: (a.evidence || []).length }" @click="toggleYellow(a)">
              <el-tag type="warning" size="small">黄</el-tag>
              <span class="dv-reason">{{ reasonLabel(a.reason) }}</span>
              <b>{{ a.code }}</b>
              <span>{{ a.name }}</span>
              <span v-if="(a.evidence || []).length" class="dv-arrow yel">{{ yellowOpen === yellowKey(a) ? '▾' : '▸' }}</span>
            </div>
          </template>
          <div v-if="hasDetail(a)" class="clause-source-body">
            <div v-if="violationOf(a)" class="dv-violation">
              <div class="dv-violation-title">违规内容</div>
              <blockquote v-for="(q, qi) in violationOf(a).quotes" :key="qi" class="dv-violation-quote">
                <span class="dv-violation-label">合同原文</span>{{ q }}
              </blockquote>
              <div v-if="violationOf(a).reason" class="dv-violation-reason">{{ violationOf(a).reason }}</div>
            </div>
            <RuleSourceList v-if="sourcesFor(a).length" :sources="sourcesFor(a)" title="条款依据" />
          </div>
        </el-popover>
        <div v-if="showBaseline(a)" class="dv-baseline">{{ baselineText(a) }}</div>
        <div v-if="a.overlays?.length" class="dv-overlay-tags">
          <el-tag v-for="o in a.overlays" :key="ruleKey(o)" type="warning" size="small">
            {{ overlayText(o) }}
          </el-tag>
        </div>
        <div v-if="a.checkHint" class="dv-adv-hint">核查内容：{{ a.checkHint }}</div>
        <div v-if="missingText(a)" class="dv-missing">缺失字段：{{ missingText(a) }}</div>
        <div v-if="yellowOpen === yellowKey(a) && (a.evidence || []).length" class="dv-ev yel">
          <div class="dv-ev-h">命中依据</div>
          <div v-for="(e, j) in a.evidence" :key="j" class="dv-ev-row">
            <span class="dv-ev-check">✓</span>
            <span>{{ e.label }}：{{ e.actual }}</span>
            <span class="dv-ev-req">要求 {{ e.opLabel }} {{ e.expected }}</span>
          </div>
        </div>
      </div>
    </div>

    <div v-if="unhitRules.length" class="dv-unhit">
      <button type="button" class="dv-unhit-h" @click="unhitOpen = !unhitOpen">
        未命中规则（绿）· {{ unhitRules.length }} 条
        <span>{{ unhitOpen ? '收起' : '展开' }}</span>
      </button>
      <div v-if="unhitOpen">
        <el-popover v-for="r in unhitRules" :key="ruleKey(r)" :disabled="!sourcesFor(r).length" trigger="hover" placement="top-start" :fallback-placements="['bottom-start', 'top-start', 'bottom', 'top']" :width="680" :popper-options="clausePopperOptions" :show-after="150" popper-class="clause-source-popper">
          <template #reference>
            <div class="dv-unhit-row">
              <el-tag type="success" size="small" effect="plain">绿</el-tag>
              <b>{{ r.code }}</b>
              <span>{{ r.name }}</span>
              <div v-if="showBaseline(r)" class="dv-baseline">{{ baselineText(r) }}</div>
              <div v-if="r.overlays?.length" class="dv-overlay-tags">
                <el-tag v-for="o in r.overlays" :key="ruleKey(o)" type="warning" size="small">
                  {{ overlayText(o) }}
                </el-tag>
              </div>
            </div>
          </template>
          <div v-if="sourcesFor(r).length" class="clause-source-body"><RuleSourceList :sources="sourcesFor(r)" title="条款依据" /></div>
        </el-popover>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { getRules } from '../api'
import { FIELD_LABEL } from '../ruleDsl'
import RuleSourceList from './RuleSourceList.vue'

const props = defineProps({ view: { type: Object, default: null } })
const hitOpen = ref(null)
const yellowOpen = ref(null)
const unhitOpen = ref(false)
const allRules = ref([])

onMounted(async () => {
  try {
    allRules.value = await getRules()
  } catch {
    allRules.value = []
  }
})

const ruleByCode = computed(() => {
  const map = new Map()
  for (const rule of allRules.value) {
    if (!rule?.code) continue
    const prev = map.get(rule.code)
    if (!prev || (prev.status !== 'published' && rule.status === 'published')) map.set(rule.code, rule)
  }
  return map
})

function sourcesFor(rule) {
  const found = ruleByCode.value.get(rule?.code)
  return Array.isArray(found?.sources) ? found.sources : []
}

function violationOf(rule) {
  const v = rule?.violation
  if (!v) return null
  const quotes = Array.isArray(v.contractQuotes) ? v.contractQuotes.filter(q => q && String(q).trim()) : []
  const reason = v.reason ? String(v.reason) : ''
  if (!quotes.length && !reason) return null
  return { quotes, reason }
}

function hasDetail(rule) {
  return sourcesFor(rule).length > 0 || !!violationOf(rule)
}

const clausePopperOptions = {
  modifiers: [
    { name: 'flip', options: { fallbackStrategy: 'bestFit', padding: 8 } },
    { name: 'preventOverflow', options: { padding: 8, altAxis: true } },
    {
      name: 'clauseSourceMaxHeight',
      phase: 'beforeWrite',
      fn({ state, instance }) {
        const side = String(state.placement || '').split('-')[0]
        const ref = state.rects.reference
        const vh = window.innerHeight
        const space = side === 'top' ? ref.top - 20 : vh - ref.bottom - 20
        const maxBody = Math.max(120, space - 28)
        instance.elements.popper?.style.setProperty('--clause-pop-max-h', `${maxBody}px`)
      }
    }
  ]
}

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

function yellowKey(a) {
  return (a.code || '') + '|' + (a.obligationKey || '') + '|' + (a.reason || '')
}

function ruleKey(rule) {
  return (rule?.code || '') + '|' + (rule?.obligationKey || '')
}

const overlayAnomalies = computed(() => props.view?.overlayAnomalies || [])

const RELATION_LABEL = {
  STRICTER: '更严',
  EQUAL: '同标准',
  LOOSER: '宽于底线',
  NO_BASELINE: '无公共基线'
}

function relationLabel(relation) {
  return RELATION_LABEL[relation] || relation || ''
}

function showBaseline(r) {
  return r?.tier === 'COMPANY' && (r.baseline || r.baselineRelation)
}

function baselineText(r) {
  if (!r?.baseline) return '公共基线：无公共基线'
  const rel = relationLabel(r.baselineRelation || r.baseline.relation)
  const hit = r.baselineHit ? '已命中' : '未触发'
  return `公共基线：${r.baseline.code || ''} ${r.baseline.name || ''}（${rel}，本次${hit}）`
}

function overlayText(o) {
  return `公司制度 ${o?.code || ''} 宽于公共底线，本次按公共基线执行`
}

function toggleYellow(a) {
  if (!(a.evidence || []).length) return
  const key = yellowKey(a)
  yellowOpen.value = yellowOpen.value === key ? null : key
}

const dvRoles = { LESSOR: '出租方', LESSEE: '承租方', THIRD: '第三方' }
const REASON_LABEL = {
  EXCEPTION: '例外待核实',
  UNVERIFIABLE: '核验待确认',
  MISSING_FACT: '关键事实待补充'
}

const policyRows = computed(() => props.view?.policies || [])
const segmentLabel = computed(() =>
  ({ GOVERNMENT: '政府物业租赁', COLLECTIVE: '集体物业租赁' })[props.view?.leaseSegment] || '—')

function legacyRules() {
  return (props.view?.points || []).flatMap(p => p.rules || [])
}

const allHits = computed(() => {
  if (Array.isArray(props.view?.hitRules)) return props.view.hitRules
  return legacyRules().filter(r => r.hit)
})

const redHits = computed(() => allHits.value.filter(r => r.severity === '红'))

const yellowItems = computed(() => {
  if (Array.isArray(props.view?.advisories)) return props.view.advisories
  const rules = legacyRules()
  const missing = rules.filter(r => !r.hit && (r.missing || []).length).map(r => ({
    ...r,
    reason: r.reason || 'MISSING_FACT',
    severity: '黄'
  }))
  const yellowHits = allHits.value.filter(r => r.severity !== '红').map(r => ({
    ...r,
    reason: r.reason || (String(r.checkHint || '').includes('例外') ? 'EXCEPTION' : 'UNVERIFIABLE'),
    hit: true
  }))
  return [...missing, ...yellowHits]
})

const unhitRules = computed(() => {
  if (Array.isArray(props.view?.unhitRules)) return props.view.unhitRules
  return legacyRules().filter(r => !r.hit && !(r.missing || []).length)
})

function reasonLabel(reason) {
  return REASON_LABEL[reason] || '待人工核查'
}

function missingText(a) {
  if (Array.isArray(a.missingLabels) && a.missingLabels.length) return a.missingLabels.join('、')
  return (a.missing || []).map(f => FIELD_LABEL[f] || f).join('、')
}

function roleLabel(role) {
  return dvRoles[role] || role || '当事人'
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
.dv-advisories { background: #fffaf2; border: 1px solid #f3d19e; border-radius: 8px; padding: 8px 10px; margin-bottom: 10px; }
.dv-adv-h { font-size: 12.5px; font-weight: 700; color: #b7791f; margin-bottom: 4px; }
.dv-adv-row { padding: 5px 0; border-top: 1px dashed #f0dfc0; font-size: 13px; }
.dv-adv-row:first-of-type { border-top: none; }
.dv-adv-hint { margin-top: 3px; font-size: 12px; color: #8a6d3b; line-height: 1.6; }
.dv-reason { font-size: 12px; color: #b7791f; background: #fff3df; border-radius: 4px; padding: 0 6px; }
.dv-rule { padding: 7px 0; border-top: 1px dashed #e1e9f5; font-size: 13px; }
.dv-rule:first-of-type { border-top: none; }
.dv-rule-h { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.dv-missing { margin-top: 2px; font-size: 12px; color: #5d6f88; }
.dv-included { margin-top: 4px; font-size: 12px; color: #8a6d3b; background: #fffaf2; border-left: 3px solid #e6a23c; border-radius: 4px; padding: 4px 8px; line-height: 1.6; }
.dv-included-item { margin-left: 6px; }
.dv-rule-h.clickable { cursor: pointer; }
.dv-arrow { font-size: 11px; color: #b4321f; }
.dv-arrow.yel { color: #b7791f; }
.dv-ev { margin-top: 4px; background: #fff; border: 1px solid #f0d9d5; border-radius: 6px; padding: 6px 10px; }
.dv-ev.yel { border-color: #f3d19e; }
.dv-ev-h { font-size: 12px; color: #8a94a6; margin-bottom: 3px; }
.dv-ev-row { display: flex; align-items: baseline; gap: 8px; font-size: 12.5px; padding: 1px 0; }
.dv-ev-check { color: #1E9E6A; font-weight: 700; }
.dv-ev-req { margin-left: auto; font-size: 12px; color: #5d6f88; }
.dv-unhit { background: #f4fbf7; border: 1px solid #d7efe3; border-radius: 8px; padding: 8px 10px; }
.dv-unhit-h { width: 100%; display: flex; justify-content: space-between; align-items: center; background: none; border: none; padding: 0; cursor: pointer; font-size: 12.5px; font-weight: 700; color: #1E9E6A; }
.dv-unhit-h span { font-weight: 500; color: #5d6f88; }
.dv-unhit-row { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; padding: 5px 0; border-top: 1px dashed #d7efe3; font-size: 13px; }
.dv-baseline { width: 100%; margin-top: 2px; font-size: 12px; color: #8a6d3b; line-height: 1.5; }
.dv-overlay-tags { width: 100%; display: flex; flex-wrap: wrap; gap: 4px; margin-top: 3px; }
.dv-overlay-anomalies { display: flex; flex-wrap: wrap; gap: 4px; margin-bottom: 8px; }
.dv-violation { border: 1px solid #f0d9d5; background: #fff8f7; border-radius: 8px; padding: 8px 12px; margin-bottom: 8px; }
.dv-violation-title { font-weight: 700; font-size: 13px; color: #b4321f; margin-bottom: 4px; }
.dv-violation-quote { margin: 4px 0; padding: 6px 10px; background: #fff; border-left: 3px solid #e6a23c; color: #46566d; white-space: pre-wrap; font-size: 13px; line-height: 1.6; }
.dv-violation-label { display: inline-block; font-size: 12px; color: #8a6d3b; margin-right: 6px; }
.dv-violation-reason { font-size: 12.5px; color: #5d6f88; line-height: 1.6; margin-top: 4px; }
.hint { font-size: 12px; color: #8b97a8; }
</style>
