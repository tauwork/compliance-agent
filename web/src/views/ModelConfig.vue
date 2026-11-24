<template>
  <div class="wrap">
    <div class="head">
      <div>
        <h2 class="pt">模型配置</h2>
        <p class="pdesc">核心合规判定不依赖大模型；此处配置影响政策拆解、归因分析与对话助手</p>
      </div>
      <el-button type="primary" @click="openCreate">＋ 新增服务商</el-button>
    </div>

    <el-alert v-if="!loading && !forbidden" :title="alertText" :type="alertType" :closable="false" show-icon class="alert" />
    <el-alert v-if="forbidden" title="仅系统管理员可查看模型配置" type="error" :closable="false" show-icon class="alert" />

    <div v-if="items.length" class="grid">
      <div v-for="p in items" :key="p.id" class="card" :class="{ off: !p.enabled }">
        <div class="card-head">
          <span class="dot" :class="{ on: p.enabled }"></span>
          <span class="name" :title="p.name">{{ p.name }}</span>
          <el-tag v-if="p.isDefault" size="small" effect="dark" class="tag">默认</el-tag>
        </div>

        <div class="row">
          <span class="k">Base URL</span>
          <span class="v mono" :title="p.baseUrl">{{ p.baseUrl }}</span>
        </div>
        <div class="row">
          <span class="k">模型</span>
          <span class="v">对话 {{ p.chatModel }}<template v-if="p.reasonerModel"> · 推理 {{ p.reasonerModel }}</template></span>
        </div>
        <div class="row">
          <span class="k">密钥</span>
          <span class="v" :class="{ warn: !p.hasKey }">{{ keyText(p) }}</span>
        </div>
        <div class="row">
          <span class="k">上次测试</span>
          <span class="v" :class="p.lastTestOk === true ? 'good' : (p.lastTestOk === false ? 'warn' : '')">{{ testText(p) }}</span>
        </div>
        <div v-if="p.remark" class="remark" :title="p.remark">{{ p.remark }}</div>

        <div class="card-ft">
          <el-button link type="primary" @click="openEdit(p)">编辑</el-button>
          <el-button link :disabled="p.isDefault || !p.enabled" @click="makeDefault(p)">设为默认</el-button>
          <el-button link @click="toggle(p)">{{ p.enabled ? '停用' : '启用' }}</el-button>
          <el-button link type="danger" @click="remove(p)">删除</el-button>
        </div>
      </div>
    </div>

    <el-card v-else-if="!loading && !forbidden" shadow="never" class="empty">
      <div class="empty-t">还没有配置任何模型服务商</div>
      <div class="empty-d">点右上角「新增服务商」填 Base URL 与 API Key，或在环境变量 APP_LLM_API_KEY 中配置</div>
    </el-card>

    <el-dialog v-model="dlg" :title="form.id ? '编辑服务商' : '新增服务商'" width="560px" @closed="onClosed">
      <el-form label-width="92px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" placeholder="如 DeepSeek 主力模型" />
        </el-form-item>
        <el-form-item label="Base URL" required>
          <el-input v-model="form.baseUrl" placeholder="https://api.deepseek.com/v1" />
          <div class="hint">填到 /v1 为止，不要带 /chat/completions</div>
        </el-form-item>
        <el-form-item label="API Key">
          <el-input v-model="form.apiKey" type="password" show-password :placeholder="keyPlaceholder" />
          <div class="hint">AES-GCM 加密落库，接口只返回脱敏值；留空表示不修改</div>
        </el-form-item>
        <el-form-item label="对话模型" required>
          <el-input v-model="form.chatModel" placeholder="deepseek-chat" />
        </el-form-item>
        <el-form-item label="推理模型">
          <el-input v-model="form.reasonerModel" placeholder="deepseek-reasoner（可空）" />
        </el-form-item>
        <el-form-item label="超时秒数">
          <el-input-number v-model="form.timeoutSeconds" :min="5" :max="300" :step="5" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" placeholder="可选，例如 官方 OpenAI 兼容接口" />
        </el-form-item>
      </el-form>

      <template #footer>
        <div class="ft">
          <div class="ft-l">
            <el-button :loading="testing" @click="doTest">测试连接</el-button>
            <span v-if="testResult" class="test" :class="testResult.ok ? 'ok' : 'bad'">{{ testResult.text }}</span>
          </div>
          <div>
            <el-button @click="dlg = false">取消</el-button>
            <el-button type="primary" :loading="saving" @click="save">保存</el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createModelProvider, deleteModelProvider, getModelProviders,
  setDefaultModel, testModel, toggleModel, updateModelProvider
} from '../api'

const items = ref([])
const activeSource = ref('none')
const loading = ref(true)
const forbidden = ref(false)
const dlg = ref(false)
const saving = ref(false)
const testing = ref(false)
const testResult = ref(null)
const form = ref(blank())

function blank() {
  return {
    id: null, hasKey: false, apiKeyMasked: '',
    name: '', baseUrl: '', apiKey: '',
    chatModel: '', reasonerModel: '', timeoutSeconds: 60, remark: ''
  }
}

const activeName = computed(() => {
  const p = items.value.find(x => x.isDefault && x.enabled && x.hasKey)
  return p ? p.name : ''
})

const alertType = computed(() => ({ database: 'success', env: 'warning' }[activeSource.value] || 'info'))
const alertText = computed(() => {
  if (activeSource.value === 'database') return `当前生效：${activeName.value || '界面配置'}（界面配置）`
  if (activeSource.value === 'env') return '当前生效：环境变量（未在界面启用任何配置）'
  return '未配置任何模型，AI 功能将走确定性降级'
})

const keyPlaceholder = computed(() => form.value.id && form.value.hasKey
  ? `已配置 ${form.value.apiKeyMasked}，留空表示不修改`
  : 'sk-...')

function keyText(p) {
  if (!p.hasKey) return '未配置'
  if (p.apiKeyMasked === '****') return '密钥需重新填写'
  return `已配置 ${p.apiKeyMasked}`
}

function testText(p) {
  if (!p.lastTestAt) return '未测试'
  return p.lastTestOk ? `✓ ${p.lastTestMs || 0}ms` : '✗ 失败'
}

async function load() {
  loading.value = true
  try {
    const d = await getModelProviders()
    items.value = d.items || []
    activeSource.value = d.activeSource || 'none'
    forbidden.value = false
  } catch (e) {
    if (e.response?.status === 403) {
      forbidden.value = true
      items.value = []
    } else {
      ElMessage.error(e.response?.data?.message || '加载失败')
    }
  } finally {
    loading.value = false
  }
}

onMounted(load)

function openCreate() {
  form.value = blank()
  testResult.value = null
  dlg.value = true
}

function openEdit(p) {
  form.value = {
    id: p.id, hasKey: p.hasKey, apiKeyMasked: p.apiKeyMasked,
    name: p.name, baseUrl: p.baseUrl, apiKey: '',
    chatModel: p.chatModel, reasonerModel: p.reasonerModel || '',
    timeoutSeconds: p.timeoutSeconds || 60, remark: p.remark || ''
  }
  testResult.value = null
  dlg.value = true
}

function onClosed() {
  testResult.value = null
}

async function save() {
  if (!form.value.name || !form.value.baseUrl || !form.value.chatModel) {
    ElMessage.warning('名称、Base URL、对话模型必填')
    return
  }
  saving.value = true
  try {
    const payload = {
      name: form.value.name,
      baseUrl: form.value.baseUrl,
      apiKey: form.value.apiKey,
      chatModel: form.value.chatModel,
      reasonerModel: form.value.reasonerModel,
      timeoutSeconds: form.value.timeoutSeconds,
      remark: form.value.remark
    }
    if (form.value.id) await updateModelProvider(form.value.id, payload)
    else await createModelProvider(payload)
    dlg.value = false
    await load()
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function doTest() {
  if (!form.value.baseUrl || !form.value.chatModel) {
    ElMessage.warning('请先填写 Base URL 与对话模型')
    return
  }
  testing.value = true
  testResult.value = null
  try {
    const r = await testModel({
      // 编辑态未重填密钥时，带 id 让后端复用库里已保存的密钥
      id: form.value.id || undefined,
      baseUrl: form.value.baseUrl,
      apiKey: form.value.apiKey,
      model: form.value.chatModel,
      timeoutSeconds: form.value.timeoutSeconds
    })
    testResult.value = r.ok
      ? { ok: true, text: `连接成功 · ${r.latencyMs}ms · ${r.model}` }
      : { ok: false, text: r.message }
  } catch (e) {
    testResult.value = { ok: false, text: e.response?.data?.message || e.message }
  } finally {
    testing.value = false
  }
}

async function makeDefault(p) {
  try {
    await setDefaultModel(p.id)
    await load()
    ElMessage.success(`已将「${p.name}」设为默认`)
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '操作失败')
  }
}

async function toggle(p) {
  try {
    await toggleModel(p.id, !p.enabled)
    await load()
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '操作失败')
  }
}

async function remove(p) {
  try {
    await ElMessageBox.confirm(`删除「${p.name}」后不可恢复，确定删除？`, '删除服务商', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning'
    })
  } catch (e) {
    return
  }
  try {
    await deleteModelProvider(p.id)
    await load()
    ElMessage.success('已删除')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '删除失败')
  }
}
</script>

<style scoped>
.wrap { max-width: 1180px; }
.head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.head .pdesc { margin-bottom: 16px; }
.alert { margin-bottom: 14px; }
.grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(300px, 1fr)); gap: 16px; }
.card { border: 1px solid #e4e9f1; border-radius: 12px; background: #fff; padding: 14px 16px 8px;
  display: flex; flex-direction: column; transition: box-shadow .15s, border-color .15s; }
.card:hover { border-color: #cfdcec; box-shadow: 0 2px 10px rgba(20, 32, 51, .05); }
.card.off { background: #fafbfd; }
.card-head { display: flex; align-items: center; gap: 7px; margin-bottom: 10px; }
.dot { width: 7px; height: 7px; border-radius: 50%; background: #c6cfdb; flex: none; }
.dot.on { background: #34a853; box-shadow: 0 0 0 3px rgba(52, 168, 83, .12); }
.name { font-size: 14px; font-weight: 600; color: #0A1B33; white-space: nowrap; overflow: hidden;
  text-overflow: ellipsis; }
.tag { margin-left: auto; flex: none; }
.row { display: flex; gap: 10px; font-size: 12.5px; line-height: 1.9; }
.row .k { width: 62px; flex: none; color: #9aa7b8; }
.row .v { min-width: 0; color: #3e4e63; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.row .v.mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 12px; }
.row .v.warn { color: #c0392b; }
.row .v.good { color: #1f7a44; }
.remark { margin-top: 6px; font-size: 12px; color: #9aa7b8; white-space: nowrap; overflow: hidden;
  text-overflow: ellipsis; }
.card-ft { margin-top: 10px; padding-top: 4px; border-top: 1px solid #f1f4f9; display: flex; flex-wrap: wrap;
  gap: 4px; }
.card-ft .el-button { margin-left: 0; font-size: 12.5px; }
.empty { padding: 26px; text-align: center; }
.empty-t { font-size: 14px; color: #0A1B33; font-weight: 600; }
.empty-d { font-size: 12.5px; color: #9aa7b8; margin-top: 6px; }
.hint { font-size: 11.5px; color: #9aa7b8; line-height: 1.6; margin-top: 2px; }
.ft { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.ft-l { display: flex; align-items: center; gap: 10px; min-width: 0; }
.test { font-size: 12.5px; line-height: 1.5; }
.test.ok { color: #1f7a44; }
.test.bad { color: #c0392b; }
</style>
