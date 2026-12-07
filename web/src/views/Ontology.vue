<template>
  <div>
    <h2 class="pt">本体库</h2>
    <p class="pdesc">本体来自知识库拆解出的义务和控制点：谁负责、阈值是什么、卡在哪个业务环节、核对哪些字段。</p>
    <el-card shadow="never">
      <el-table :data="rows" stripe empty-text="还没有拆出义务。在知识库中拆解政策后，概念会出现在这里。">
        <el-table-column prop="libraryName" label="知识库" width="140" />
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
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { getOntology } from '../api'

const rows = ref([])
onMounted(async () => { rows.value = await getOntology() })
</script>
