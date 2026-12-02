<template>
  <div class="wrap">
    <div class="head">
      <div>
        <h2 class="pt">模型配置</h2>
        <p class="pdesc">核心合规判定不依赖大模型；此处配置影响政策拆解、归因分析、对话助手与语义检索</p>
      </div>
      <el-button type="primary" @click="openCreate">+ 新增服务商</el-button>
    </div>

    <el-alert v-if="!loading && !forbidden" :title="alertText" :type="alertType" :closable="false" show-icon class="alert" />
    <el-alert v-if="forbidden" title="仅系统管理员可查看模型配置" type="error" :closable="false" show-icon class="alert" />

    <el-tabs v-model="activeType" class="tabs">
      <el-tab-pane v-for="t in tabs" :key="t.value" :label="t.label" :name="t.value" />
    </el-tabs>

    <div v-if="filtered.length" class="grid">
      <div v-for="p in filtered" :key="p.id" class="card" :class="{ off: !p.enabled }">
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
          <span class="v">{{ modelText(p) }}</span>
        </div>
        <div v-if="p.modelType === 'EMBEDDING'" class="row">
          <span class="k">维度/上下文</span>
          <span class="v" :class="{ warn: !p.dim }">{{ p.dim || '未探测' }} / {{ p.maxTokens || 512 }} tokens</span>
        </div>
        <div class="row">
          <span class="k">密钥</span>
          <span class="v" :class="{ warn: !p.hasKey && p.modelType === 'LLM' }">{{ keyText(p) }}</span>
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
      <div class="empty-t">当前分类还没有模型服务商</div>
      <div class="empty-d">点右上角「新增服务商」，或在迁移后刷新页面使用内置本地 TEI 配置</div>
    </el-card>

    <el-dialog v-model="dlg" :title="form.id ? '编辑服务商' : '新增服务商'" width="580px" @closed="onClosed">
      <el-form label-width="96px">
        <el-form-item label="类型" required>
          <el-select v-model="form.modelType" style="width: 100%">
            <el-option v-for="t in tabs" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.name" placeholder="如 DeepSeek 主力模型 / 本地向量模型" />
        </el-form-item>
        <el-form-item label="Base URL" required>
          <el-input v-model="form.baseUrl" placeholder="LLM: https://api.deepseek.com/v1；TEI: http://embed:80" />
          <div class="hint">填到 /v1 或 TEI 根地址为止，不要带 /chat/completions、/embed、/rerank</div>
        </el-form-item>
        <el-form-item label="API Key">
          <el-input v-model="form.apiKey" type="password" show-password :placeholder="keyPlaceholder" />
          <div class="hint">AES-GCM 加密落库，接口只返回脱敏值；本地 TEI 可留空</div>
        </el-form-item>
        <el-form-item :label="form.modelType === 'LLM' ? '对话模型' : '模型名称'" required>
          <el-input v-model="form.modelName" :placeholder="modelPlaceholder" />
        </el-form-item>
        <el-form-item v-if="form.modelType === 'LLM'" label="推理模型">
          <el-input v-model="form.reasonerModel" placeholder="deepseek-reasoner（可空）" />
        </el-form-item>
        <el-form-item v-if="form.modelType === 'EMBEDDING'" label="维度">
          <el-input v-model.number="form.dim" disabled placeholder="点“测试连接”自动探测" />
          <div class="hint">手填维度必错；维度决定 HNSW 部分索引，填错会静默全表扫</div>
        </el-form-item>
        <el-form-item v-if="form.modelType === 'EMBEDDING'" label="上下文 tokens">
          <el-input-number v-model="form.maxTokens" :min="128" :max="32768" :step="128" />
          <div class="hint">决定切分粒度：target_chars = max_tokens × 0.75，splitter_ver = v1:max_tokens</div>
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

const tabs = [
  { value: 'LLM', label: '对话模型' },
  { value: 'EMBEDDING', label: '向量模型' },
  { value: 'RERANKER', label: '重排模型' }
]

const items = ref([])
const activeType = ref('LLM')
const activeSourceByType = ref({})
const loading = ref(true)
const forbidden = ref(false)
const dlg = ref(false)
const saving = ref(false)
const testing = ref(false)
const testResult = ref(null)
const form = ref(blank())

const filtered = computed(() => items.value.filter(p => (p.modelType || 'LLM') === activeType.value))

function blank() {
  return {
    id: null, hasKey: false, apiKeyMasked: '',
    modelType: 'LLM', name: '', baseUrl: '', apiKey: '',
    modelName: '', reasonerModel: '', dim: null, maxTokens: 512,
    timeoutSeconds: 60, remark: ''
  }
}

const alertType = computed(() => {
  const s = activeSourceByType.value[activeType.value]
  return s === 'database' ? 'success' : (s === 'env' ? 'warning' : 'info')
})
const alertText = computed(() => {
  const s = activeSourceByType.value[activeType.value]
  if (s === 'database') return `当前分类已启用默认配置（界面配置）`
  if (s === 'env') return '当前分类未在界面启用默认配置，回退环境变量'
  return '当前分类未配置默认模型；相关能力将走确定性降级或纯词面检索'
})

const keyPlaceholder = computed(() => form.value.id && form.value.hasKey
  ? `已配置 ${form.value.apiKeyMasked}，留空表示不修改`
  : 'sk-...（本地 TEI 可留空）')

const modelPlaceholder = computed(() => form.value.modelType === 'LLM'
  ? 'deepseek-chat'
  : (form.value.modelType === 'EMBEDDING' ? 'BAAI/bge-large-zh-v1.5' : 'BAAI/bge-reranker-v2-m3'))

function modelText(p) {
  if (p.modelType === 'LLM') {
    return `对话 ${p.chatModel}` + (p.reasonerModel ? ` · 推理 ${p.reasonerModel}` : '')
  }
  return p.modelName || p.chatModel
}

function keyText(p) {
  if (!p.hasKey) return p.modelType === 'LLM' ? '未配置' : '本地服务免密钥'
  if (p.apiKeyMasked === '****') return '密钥需重新填写'
  return `已配置 ${p.apiKeyMasked}`
}

function testText(p) {
  if (!p.lastTestAt) return '未测试'
  return p.lastTestOk ? `正常 · ${p.lastTestMs || 0}ms` : '失败'
}

async function load() {
  loading.value = true
  try {
    const d = await getModelProviders()
    items.value = d.items || []
    activeSourceByType.value = d.activeSourceByType || {}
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
  form.value.modelType = activeType.value
  testResult.value = null
  dlg.value = true
}

function openEdit(p) {
  form.value = {
    id: p.id, hasKey: p.hasKey, apiKeyMasked: p.apiKeyMasked,
    modelType: p.modelType || 'LLM',
    name: p.name, baseUrl: p.baseUrl, apiKey: '',
    modelName: p.modelName || p.chatModel || '',
    reasonerModel: p.reasonerModel || '',
    dim: p.dim || null,
    maxTokens: p.maxTokens || 512,
    timeoutSeconds: p.timeoutSeconds || 60,
    remark: p.remark || ''
  }
  testResult.value = null
  dlg.value = true
}

function onClosed() {
  testResult.value = null
}

async function save() {
  if (!form.value.name || !form.value.baseUrl || !form.value.modelName) {
    ElMessage.warning('名称、Base URL、模型名称必填')
    return
  }
  saving.value = true
  try {
    const payload = {
      modelType: form.value.modelType,
      name: form.value.name,
      baseUrl: form.value.baseUrl,
      apiKey: form.value.apiKey,
      modelName: form.value.modelName,
      // 对话模型复用 chatModel；向量/重排也写同一列，保证旧表 NOT NULL 约束
      chatModel: form.value.modelName,
      reasonerModel: form.value.reasonerModel,
      dim: form.value.modelType === 'EMBEDDING' ? form.value.dim : null,
      maxTokens: form.value.modelType === 'EMBEDDING' ? form.value.maxTokens : null,
      timeoutSeconds: form.value.timeoutSeconds,
      remark: form.value.remark
    }
    if (form.value.id) await updateModelProvider(form.value.id, payload)
    else await createModelProvider(payload)
    dlg.value = false
    activeType.value = form.value.modelType
    await load()
    ElMessage.success('已保存')
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function doTest() {
  if (!form.value.baseUrl || !form.value.modelName) {
    ElMessage.warning('请先填写 Base URL 与模型名称')
    return
  }
  testing.value = true
  testResult.value = null
  try {
    const r = await testModel({
      id: form.value.id || undefined,
      modelType: form.value.modelType,
      baseUrl: form.value.baseUrl,
      apiKey: form.value.apiKey,
      model: form.value.modelName,
      timeoutSeconds: form.value.timeoutSeconds
    })
    if (r.ok && form.value.modelType === 'EMBEDDING' && r.dim) {
      form.value.dim = r.dim
    }
    testResult.value = r.ok
      ? { ok: true, text: `连接成功 · ${r.latencyMs}ms` + (r.dim ? ` · 维度 ${r.dim}` : '') + (r.scoreMin != null ? ` · 分数 ${r.scoreMin}~${r.scoreMax}` : '') }
      : { ok: false, text: r.message }
  } catch (e) {
    testResult.value = { ok: false, text: e.response?.data?.message || e.message }
  } finally {
    testing.value = false
  }
}

async function makeDefault(p) {
  try {
    const r = await setDefaultModel(p.id)
    await load()
    const extra = r.enqueued ? `，已入队 ${r.enqueued} 条向量任务` : ''
    ElMessage.success(`已将「${p.name}」设为默认${extra}`)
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
.tabs { margin-bottom: 4px; }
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
.row .k { width: 74px; flex: none; color: #9aa7b8; }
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
