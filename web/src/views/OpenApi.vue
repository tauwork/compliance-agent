<template>
  <div>
    <h2 class="pt">对外接口</h2>
    <p class="pdesc">业务系统对接这些接口。请求头带上 X-User-Id，按该用户的菜单和知识库权限处理。</p>
    <el-card shadow="never">
      <el-table :data="rows" stripe>
        <el-table-column prop="group" label="分组" width="120" />
        <el-table-column prop="method" label="方法" width="90" />
        <el-table-column prop="path" label="路径" min-width="260" />
        <el-table-column prop="summary" label="说明" min-width="280" />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { getOpenApi } from '../api'

const rows = ref([])
onMounted(async () => { rows.value = await getOpenApi() })
</script>
