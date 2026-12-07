<template>
  <div>
    <h2 class="pt">角色管理</h2>
    <p class="pdesc">角色只负责身份。能看哪些菜单、能进哪些知识库，在权限管理里配置。</p>
    <el-button type="primary" style="margin-bottom: 14px" @click="openCreate">＋ 新建角色</el-button>
    <el-card shadow="never">
      <el-table :data="roles" stripe>
        <el-table-column prop="name" label="角色名称" width="160" />
        <el-table-column prop="code" label="编码" width="140" />
        <el-table-column prop="remark" label="说明" min-width="220" />
        <el-table-column prop="userCount" label="用户数" width="90" />
        <el-table-column label="操作" width="120">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="dlg" :title="form.id ? '编辑角色' : '新建角色'" width="440px">
      <el-form label-width="80px">
        <el-form-item label="名称"><el-input v-model="form.name" /></el-form-item>
        <el-form-item label="编码"><el-input v-model="form.code" :disabled="!!form.id" placeholder="如 auditor" /></el-form-item>
        <el-form-item label="说明"><el-input v-model="form.remark" type="textarea" :rows="3" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dlg = false">取消</el-button>
        <el-button type="primary" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { createRole, getRoles, updateRole } from '../api'

const roles = ref([])
const dlg = ref(false)
const form = ref({ id: null, code: '', name: '', remark: '' })

onMounted(load)
async function load() { roles.value = await getRoles() }
function openCreate() {
  form.value = { id: null, code: '', name: '', remark: '' }
  dlg.value = true
}
function openEdit(row) {
  form.value = { id: row.id, code: row.code, name: row.name, remark: row.remark || '' }
  dlg.value = true
}
async function save() {
  try {
    if (form.value.id) await updateRole(form.value.id, { name: form.value.name, remark: form.value.remark })
    else await createRole(form.value)
    dlg.value = false
    await load()
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  }
}
</script>
