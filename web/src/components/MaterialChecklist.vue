<template>
  <el-card shadow="never" class="material-checklist">
    <template #header>
      <span>材料核对</span>
      <span class="mcl-tip">材料名来自申报材料模板（published 规则聚合），只需勾选</span>
    </template>
    <el-empty v-if="!rows.length" description="该场景暂无申报材料要求" :image-size="60" />
    <el-table v-else :data="rows" size="small" border>
      <el-table-column label="材料" min-width="180">
        <template #default="{ row }">
          <span>{{ row.materialName }}</span>
          <el-tag v-if="!row.required" size="small" type="info" class="mcl-tag">条件性</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="是否提交" width="120">
        <template #default="{ row }">
          <el-select v-model="row.submitted" size="small" clearable placeholder="未填报">
            <el-option label="已提交" :value="true" />
            <el-option label="未提交" :value="false" />
          </el-select>
        </template>
      </el-table-column>
      <el-table-column label="内容要求（未写明即违规）" min-width="260">
        <template #default="{ row }">
          <div v-for="(c, i) in row.contents" :key="c.content" class="mcl-content">
            <span class="mcl-content-name">{{ c.content }}</span>
            <el-select v-model="c.present" size="small" clearable placeholder="未填报" style="width: 96px">
              <el-option label="已写明" :value="true" />
              <el-option label="未写明" :value="false" />
            </el-select>
          </div>
          <span v-if="!row.contents.length" class="mcl-none">—</span>
        </template>
      </el-table-column>
      <el-table-column label="备注" min-width="120">
        <template #default="{ row }">
          <el-input v-model="row.note" size="small" placeholder="备注" />
        </template>
      </el-table-column>
    </el-table>
  </el-card>
</template>

<script setup>
import { ref, watch, onMounted } from 'vue'
import { getMaterialChecklist } from '../api'

/**
 * 申报材料核对区块：lease/asset/guarantee 申报单共用。
 * 行数据由 published 规则聚合预填（材料名只读），提交人只做勾选；
 * v-model 输出 MaterialCheckRow 结构：{materialName, submitted, contents:[{content, present}], note}。
 */
const props = defineProps({
  scenario: { type: String, required: true },
  // 租赁条线：模板只取同条线的材料要求
  leaseSegment: { type: String, default: '' },
  modelValue: { type: Array, default: () => [] }
})
const emit = defineEmits(['update:modelValue'])

const rows = ref([])

function buildRows(items) {
  return (items || []).map(item => ({
    materialName: item.materialName,
    required: item.required !== false,
    submitted: null,
    contents: (item.contents || []).map(content => ({ content, present: null })),
    note: ''
  }))
}

async function load() {
  try {
    const items = await getMaterialChecklist(props.scenario, false, props.leaseSegment)
    rows.value = buildRows(items)
    emit('update:modelValue', rows.value)
  } catch (e) {
    // 模板拉取失败按无材料要求处理，不阻断表单
    rows.value = []
    emit('update:modelValue', rows.value)
  }
}

// 勾选变化即时同步给父表单（rows 内部字段为响应式引用，直接 emit 同一数组）
watch(rows, v => emit('update:modelValue', v), { deep: true })
watch(() => [props.scenario, props.leaseSegment], load)
onMounted(load)
</script>

<style scoped>
.material-checklist { margin-top: 12px; }
.mcl-tip { margin-left: 8px; font-size: 12px; color: #909399; }
.mcl-tag { margin-left: 6px; }
.mcl-content { display: flex; align-items: center; gap: 8px; margin-bottom: 4px; }
.mcl-content-name { flex: 1; font-size: 12px; }
.mcl-none { color: #c0c4cc; }
</style>
