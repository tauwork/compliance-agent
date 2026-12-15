<template>
  <div class="snap">
    <button type="button" class="snap-head" @click="open = !open">
      <span class="snap-title">申报表单快照</span>
      <span class="snap-count">{{ totalCount }} 项</span>
      <span class="snap-hint">{{ open ? '收起' : '展开完整表单' }}</span>
      <svg class="snap-arrow" :class="{ open }" viewBox="0 0 24 24" aria-hidden="true">
        <path d="M9 6l6 6-6 6" />
      </svg>
    </button>
    <div v-show="open" class="snap-body">
      <section v-for="g in groups" :key="g.title" class="snap-group">
        <div class="snap-gtitle">{{ g.title }}</div>
        <div class="snap-grid">
          <div v-for="f in g.fields" :key="f.key" class="snap-item">
            <span class="snap-label">{{ f.label }}</span>
            <span class="snap-value" :class="{ empty: isEmptyValue(formData[f.key]) }">
              {{ displayFieldValue(f, formData[f.key]) }}
            </span>
          </div>
        </div>
      </section>

      <section v-if="materialRows.length" class="snap-group">
        <div class="snap-gtitle">材料核对</div>
        <div v-for="(row, i) in materialRows" :key="i" class="snap-mat">
          <div class="snap-mat-head">
            <span class="snap-mat-name">{{ row.materialName }}</span>
            <span class="snap-state" :class="stateClass(row.submitted)">{{ submitText(row.submitted) }}</span>
          </div>
          <div v-for="c in row.contents || []" :key="c.content" class="snap-mat-content">
            <span>{{ c.content }}</span>
            <span class="snap-state" :class="stateClass(c.present)">{{ presentText(c.present) }}</span>
          </div>
          <div v-if="row.note" class="snap-mat-note">备注：{{ row.note }}</div>
        </div>
      </section>

      <div v-if="formData.extractionNote" class="snap-note">附件读取说明：{{ formData.extractionNote }}</div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { displayFieldValue, isEmptyValue, schemaFor } from '../precheckSchema'

const props = defineProps({
  scenario: { type: String, default: '' },
  form: { type: Object, default: () => ({}) }
})

const open = ref(true)
const groups = computed(() => schemaFor(props.scenario))
const formData = computed(() => props.form || {})
const materialRows = computed(() => formData.value.materialRows || [])
const totalCount = computed(() =>
  groups.value.reduce((sum, g) => sum + (g.fields?.length || 0), 0)
)

function submitText(v) {
  if (v === true) return '已提交'
  if (v === false) return '未提交'
  return '未填报'
}

function presentText(v) {
  if (v === true) return '已写明'
  if (v === false) return '未写明'
  return '未填报'
}

function stateClass(v) {
  if (v === true) return 'ok'
  if (v === false) return 'warn'
  return 'idle'
}
</script>

<style scoped>
.snap { margin-top: 8px; border: 1px solid #e4e9f1; border-radius: 8px; background: #fff; overflow: hidden; }
.snap-head { display: flex; align-items: center; gap: 6px; width: 100%; padding: 7px 10px;
  border: none; background: #f6f9fd; cursor: pointer; font-family: inherit; text-align: left; }
.snap-head:hover { background: #eef4fb; }
.snap-title { font-size: 12.5px; font-weight: 600; color: #0A1B33; }
.snap-count { min-width: 18px; height: 18px; padding: 0 5px; border-radius: 9px; background: #E6F1FB;
  color: #2C75B8; font-size: 11px; font-weight: 600; display: inline-flex; align-items: center;
  justify-content: center; }
.snap-hint { margin-left: auto; font-size: 11.5px; color: #9aa7b8; }
.snap-arrow { width: 12px; height: 12px; stroke: #9aa7b8; fill: none; stroke-width: 2;
  stroke-linecap: round; stroke-linejoin: round; transition: transform .18s; }
.snap-arrow.open { transform: rotate(90deg); }
.snap-body { padding: 8px 10px 10px; }
.snap-group + .snap-group { margin-top: 10px; padding-top: 8px; border-top: 1px dashed #e8edf4; }
.snap-gtitle { font-size: 12px; font-weight: 600; color: #2C75B8; margin-bottom: 6px; }
.snap-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 4px 14px; }
.snap-item { display: flex; gap: 8px; font-size: 12px; line-height: 1.65; min-width: 0; }
.snap-label { flex: none; min-width: 104px; color: #7b8aa0; }
.snap-value { flex: 1; min-width: 0; color: #1f2d3d; word-break: break-word; }
.snap-value.empty { color: #b0b8c4; }
.snap-mat { padding: 5px 0; border-top: 1px solid #f2f5f9; }
.snap-mat:first-of-type { border-top: none; }
.snap-mat-head { display: flex; align-items: center; justify-content: space-between; gap: 8px;
  font-size: 12px; color: #3e4e63; }
.snap-mat-name { font-weight: 500; }
.snap-mat-content { display: flex; align-items: center; justify-content: space-between; gap: 8px;
  margin: 3px 0 0 10px; font-size: 11.5px; color: #6d7d92; }
.snap-mat-note { margin: 3px 0 0 10px; font-size: 11.5px; color: #9aa7b8; }
.snap-state { flex: none; padding: 1px 6px; border-radius: 9px; font-size: 11px; border: 1px solid transparent; }
.snap-state.ok { color: #1E9E6A; background: #eef8f3; border-color: #cfeade; }
.snap-state.warn { color: #c0392b; background: #fdf1f0; border-color: #f3d3cf; }
.snap-state.idle { color: #8b97a8; background: #f4f6f9; border-color: #e4e9f1; }
.snap-note { margin-top: 8px; font-size: 11.5px; color: #7b8aa0; }
</style>
