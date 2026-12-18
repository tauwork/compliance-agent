<template>
  <div v-if="sources.length" class="rule-source">
    <div v-if="title" class="source-title">{{ title }}</div>
    <div v-for="(s, i) in sources" :key="s.id ?? `${s.policyId}-${s.clauseId}-${s.clauseNo}-${i}`" class="source-row">
      <div>
        <b>{{ policyTitleText(s.policyTitle) || ('政策 #' + s.policyId) }}</b>
        <el-tag size="small" effect="plain" style="margin-left:6px" :title="roleHint(s.sourceRole)">
          {{ roleLabel(s.sourceRole) }}
        </el-tag>
      </div>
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
      <blockquote v-if="s.quote">
        <span class="src-label">条款原文</span>
        <template v-if="collapsible(s)">
          <template v-if="isExpanded(s, i)">
            <span>{{ quotePart(s, 'before') }}</span><mark class="clause-item-mark">{{ quotePart(s, 'item') }}</mark><span>{{ quotePart(s, 'after') }}</span>
          </template>
          <template v-else>{{ quotePart(s, 'item') }}</template>
          <button type="button" class="quote-toggle" @click="toggle(s, i)">{{ isExpanded(s, i) ? '收起' : '展开整条' }}</button>
        </template>
        <template v-else>{{ s.quote }}</template>
      </blockquote>
    </div>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'

const props = defineProps({
  sources: { type: Array, default: () => [] },
  title: { type: String, default: '' }
})

const expanded = ref({})
watch(() => props.sources, () => { expanded.value = {} })

function sourceKey(s, i) {
  return s.id ?? `${s.policyId ?? ''}-${s.clauseId ?? ''}-${i}`
}
function collapsible(s) {
  if (!s?.quote || !s?.itemText) return false
  if (s.itemStart == null || s.itemEnd == null) return false
  if (s.itemStart < 0 || s.itemEnd > s.quote.length || s.itemStart >= s.itemEnd) return false
  return s.itemEnd - s.itemStart !== s.quote.length
}
function quotePart(s, part) {
  if (part === 'before') return s.quote.slice(0, s.itemStart)
  if (part === 'item') return s.quote.slice(s.itemStart, s.itemEnd)
  return s.quote.slice(s.itemEnd)
}
function isExpanded(s, i) {
  return !!expanded.value[sourceKey(s, i)]
}
function toggle(s, i) {
  const key = sourceKey(s, i)
  expanded.value = { ...expanded.value, [key]: !expanded.value[key] }
}
function policyTitleText(title) {
  const raw = String(title || '').trim()
  if (!raw) return ''
  return `《${raw.replace(/^《+/, '').replace(/》+$/, '')}》`
}
function roleLabel(role) {
  if (role === 'INCLUDED') return '纳入依据'
  if (role === 'REFERENCE') return '参照'
  return '主依据'
}
function roleHint(role) {
  return role === 'INCLUDED' ? '并入本规则的同一条款出处' : ''
}
</script>

<style scoped>
.rule-source { border: 1px solid #e6edf7; background: #f8fbff; border-radius: 8px; padding: 10px 12px; margin-top: 10px; }
.rule-source:first-child { margin-top: 0; }
.source-title { font-weight: 700; margin-bottom: 6px; font-size: 13px; }
.source-row { padding: 6px 0; border-top: 1px dashed #e1e9f5; font-size: 13px; }
.source-row:first-of-type { border-top: none; }
.source-row blockquote { margin: 6px 0 0; padding: 6px 10px; background: #fff; border-left: 3px solid #a9c3e8; color: #46566d; white-space: pre-wrap; }
.evidence-quote { border-left-color: #e6a23c !important; background: #fffaf2 !important; }
.evidence-head { font-size: 12px; color: #8a6d3b; margin-bottom: 4px; display: flex; align-items: center; gap: 8px; }
.src-label { display: block; font-size: 12px; color: #8a94a6; margin-bottom: 2px; }
.clause-item-mark { background: #fff0c2; color: inherit; padding: 0 2px; border-radius: 2px; }
.quote-toggle { display: block; margin-top: 4px; padding: 0; border: none; background: none; color: #2f6fd0; font-size: 12px; cursor: pointer; }
.quote-toggle:hover { text-decoration: underline; }
.hint { color: #7b8aa0; font-size: 12px; line-height: 1.5; }
</style>
