<template>
  <div v-if="sources.length" class="rule-source">
    <div v-if="title" class="source-title">{{ title }}</div>
    <div v-for="s in sources" :key="s.id ?? `${s.policyId}-${s.clauseId}-${s.clauseNo}`" class="source-row">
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
      <blockquote v-if="s.quote"><span class="src-label">条款原文</span>{{ s.quote }}</blockquote>
    </div>
  </div>
</template>

<script setup>
defineProps({
  sources: { type: Array, default: () => [] },
  title: { type: String, default: '' }
})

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
.hint { color: #7b8aa0; font-size: 12px; line-height: 1.5; }
</style>
