import axios from 'axios'

const http = axios.create({ baseURL: '/api', timeout: 60000 })
http.interceptors.request.use(cfg => {
  cfg.headers['X-User-Id'] = localStorage.getItem('pcm-user-id') || '1'
  return cfg
})

// 失败请求只记录定位信息，不打印请求体，避免把申报/问答内容带进浏览器日志
http.interceptors.response.use(
  response => response,
  error => {
    const cfg = error.config || {}
    const status = error.response ? error.response.status : 'NETWORK'
    const requestId = error.response?.headers?.['x-request-id'] || '-'
    console.error(
      `[api] ${(cfg.method || 'request').toUpperCase()} ${cfg.url || ''} status=${status} requestId=${requestId}`,
      error.message
    )
    return Promise.reject(error)
  }
)

// 统计/链
export const getOverview = () => http.get('/stats/overview').then(r => r.data)
export const getPrecheckFeed = () => http.get('/precheck/feed').then(r => r.data)
export const verifyChain = () => http.get('/audit/chain/verify').then(r => r.data)
// 审计日志只读查询：按动作/业务类型/实体/关键字分页
export const getAuditLogs = (params) => http.get('/audit/logs', { params }).then(r => r.data)

// 用量看板（仅 admin / officer 菜单可见）
export const getLlmUsage = (params) => http.get('/stats/llm-usage', { params }).then(r => r.data)
export const getLlmUsageDetails = (params) => http.get('/stats/llm-usage/details', { params }).then(r => r.data)

// 规则
export const getRules = (status) => http.get('/rules', { params: { status } }).then(r => r.data)
export const getRuleSource = (id) => http.get(`/rules/${id}/source`).then(r => r.data)
export const getRuleTree = () => http.get('/rules/tree').then(r => r.data)
export const createRuleCategory = (name) => http.post('/rules/categories', { name }).then(r => r.data)
export const renameRuleCategory = (id, name) => http.put(`/rules/categories/${id}`, { name }).then(r => r.data)
export const deleteRuleCategory = (id) => http.delete(`/rules/categories/${id}`)
export const createRuleSet = (body) => http.post('/rules/sets', body).then(r => r.data)
export const assignRuleSet = (id, setId) => http.put(`/rules/${id}/set`, { setId }).then(r => r.data)
export const ruleTransition = (id, action) =>
  http.post(`/rules/${id}/transition`, {}, { params: { action } }).then(r => r.data)
export const toggleRule = (id) => http.put(`/rules/${id}/toggle`).then(r => r.data)
// 规则合并：预览只读；apply 需人工确认后显式调用
export const getMergePreview = (scenario) => http.get('/rules/merge-preview', { params: { scenario } }).then(r => r.data)
export const applyRuleMerge = (payload) => http.post('/rules/merge-apply', payload).then(r => r.data)
export const getRuleLayerRelation = (ruleId) =>
  http.get('/rule-merge/layer-relation', { params: { ruleId } }).then(r => r.data)

// 政策
export const getPolicyTree = () => http.get('/policies/tree').then(r => r.data)
export const createCategory = (name) => http.post('/policies/categories', { name }).then(r => r.data)
export const createLibrary = (body) => http.post('/policies/libraries', body).then(r => r.data)
export const getPolicies = (params) => http.get('/policies', { params }).then(r => r.data)
export const getPolicy = (id) => http.get(`/policies/${id}`).then(r => r.data)
export const getPolicySource = (id) => http.get(`/policies/${id}/source`).then(r => r.data)
export const downloadPolicySource = (id) => http.get(`/policies/${id}/source/file`, { responseType: 'blob' }).then(r => r.data)
export const createPolicy = (p) => http.post('/policies', p).then(r => r.data)
export const changePolicyLibrary = (id, libraryId) => http.put(`/policies/${id}/library`, { libraryId }).then(r => r.data)
export const deletePolicy = (id) => http.delete(`/policies/${id}`)
// 政策条款视图（只读）：条款 + 义务，用于详情页“条款”Tab
export const getPolicyClauseView = (id) => http.get(`/policies/${id}/decompose`).then(r => r.data)
// 粘贴全文的结构预览：不落库，仅返回条款/分片统计与预览列表
export const previewPolicyStructure = (body) => http.post('/policies/structure/preview', body).then(r => r.data)
export const updatePolicy = (id, p) => http.put(`/policies/${id}`, p).then(r => r.data)
export const getChunks = (id) => http.get(`/policies/${id}/chunks`).then(r => r.data)
export const rebuildChunks = (id) => http.post(`/policies/${id}/chunks/rebuild`).then(r => r.data)
export const saveChunk = (id, chunkId, body) => http.put(`/policies/${id}/chunks/${chunkId}`, body).then(r => r.data)
export const deleteChunk = (id, chunkId) => http.delete(`/policies/${id}/chunks/${chunkId}`).then(r => r.data)
export const getQas = (id) => http.get(`/policies/${id}/qas`).then(r => r.data)
export const generateQas = (id, replace) => http.post(`/policies/${id}/qas/generate`, null, { params: { replace } }).then(r => r.data)
export const createQa = (id, body) => http.post(`/policies/${id}/qas`, body).then(r => r.data)
export const deleteQa = (id, qaId) => http.delete(`/policies/${id}/qas/${qaId}`).then(r => r.data)
export const getPolicyRules = (id) => http.get(`/policies/${id}/rules`).then(r => r.data)
export const getRuleCoverage = (id) => http.get(`/policies/${id}/rule-coverage`).then(r => r.data)
export const getLegalReferences = (id) => http.get(`/policies/${id}/legal-references`).then(r => r.data)
export const getClauseItems = (id) => http.get(`/policies/${id}/clause-items`).then(r => r.data)
export const getRuleReviews = (policyId, status = 'pending') =>
  http.get('/rules/reviews', { params: { ...(policyId ? { policyId } : {}), status } }).then(r => r.data)
export const resolveRuleReview = (id, resolution, extra = {}) =>
  http.post(`/rules/reviews/${id}/resolve`, { resolution, ...extra })
export const mergeDraftReviews = (keeperRuleId, absorbedRuleIds) =>
  http.post('/rules/reviews/merge-drafts', { keeperRuleId, absorbedRuleIds }).then(r => r.data)
export const decompose = (id) => http.post(`/agent/decompose/${id}`, null, { timeout: 180000 }).then(r => r.data)

// 政策多格式摄取：fileId 是草稿，确认后才生成 policy。FormData 不要手设 Content-Type
export const ingestPolicy = (formData) => http.post('/policies/ingest', formData).then(r => r.data)
export const getIngest = (fileId) => http.get(`/policies/ingest/${fileId}`).then(r => r.data)
export const saveIngestText = (fileId, body) => http.put(`/policies/ingest/${fileId}/text`, body).then(r => r.data)
export const reparseIngest = (fileId) => http.post(`/policies/ingest/${fileId}/reparse`).then(r => r.data)
export const startIngestOcr = (fileId) => http.post(`/policies/ingest/${fileId}/ocr`).then(r => r.data)
export const confirmIngest = (fileId, body) => http.post(`/policies/ingest/${fileId}/confirm`, body || {}).then(r => r.data)
export const abandonIngest = (fileId) => http.delete(`/policies/ingest/${fileId}`).then(r => r.data)
export const getPendingIngests = (libraryId) => http.get('/policies/ingest/pending', { params: { libraryId } }).then(r => r.data)

// 系统管理
export const getBootstrap = () => http.get('/system/bootstrap').then(r => r.data)
export const createUser = (body) => http.post('/system/users', body).then(r => r.data)
export const updateUser = (id, body) => http.put(`/system/users/${id}`, body).then(r => r.data)
export const getRoles = () => http.get('/system/roles').then(r => r.data)
export const createRole = (body) => http.post('/system/roles', body).then(r => r.data)
export const updateRole = (id, body) => http.put(`/system/roles/${id}`, body).then(r => r.data)
export const getOpenApi = () => http.get('/system/openapi').then(r => r.data)
export const getRoleGrants = (id) => http.get(`/system/roles/${id}`).then(r => r.data)
export const saveRoleGrants = (id, body) => http.put(`/system/roles/${id}/grants`, body).then(r => r.data)

// 模型配置（仅管理员）
export const getModelProviders = () => http.get('/system/models').then(r => r.data)
export const createModelProvider = (b) => http.post('/system/models', b).then(r => r.data)
export const updateModelProvider = (id, b) => http.put(`/system/models/${id}`, b).then(r => r.data)
export const deleteModelProvider = (id) => http.delete(`/system/models/${id}`).then(r => r.data)
export const setDefaultModel = (id) => http.post(`/system/models/${id}/default`).then(r => r.data)
export const toggleModel = (id, enabled) => http.put(`/system/models/${id}/toggle`, null, { params: { enabled } }).then(r => r.data)
export const testModel = (b) => http.post('/system/models/test', b).then(r => r.data)

// 预审/申报（三场景）：工作台提交时带 recordHistory=1（已有会话再带 conversationId），
// 后端把本轮表单快照与预审结果写入工作台会话，返回 conversationId。
const precheckParams = (conversationId) => ({
  recordHistory: 1,
  ...(conversationId ? { conversationId } : {})
})
export const submitPrecheck = (payload, conversationId) =>
  http.post('/precheck', payload, { params: precheckParams(conversationId) }).then(r => r.data)
export const submitGuarantee = (payload, conversationId) =>
  http.post('/precheck/guarantee', payload, { params: precheckParams(conversationId) }).then(r => r.data)
// 预审会阅读附件做内容核查，耗时比普通请求长
export const submitLease = (payload, conversationId) =>
  http.post('/precheck/lease', payload, {
    params: precheckParams(conversationId),
    timeout: 180000
  }).then(r => r.data)
export const extractLeaseAttachments = (files, leaseSegment, slots) => {
  const fd = new FormData()
  files.forEach(f => fd.append('files', f))
  if (leaseSegment) fd.append('leaseSegment', leaseSegment)
  if (slots && slots.length) slots.forEach(s => fd.append('slots', s || ''))
  return http.post('/precheck/lease/extract', fd, { timeout: 120000 }).then(r => r.data)
}
export const getDeclarations = () => http.get('/declarations').then(r => r.data)
export const getGuaranteeDeclarations = () => http.get('/guarantee-declarations').then(r => r.data)
export const getLeaseDeclarations = () => http.get('/lease-declarations').then(r => r.data)

// 申报材料核对模板（聚合 published 规则 dsl 中 declaration_material 的材料行）；租赁场景按条线取模板
export const getMaterialChecklist = (scenario, includeDrafts = false, leaseSegment) =>
  http.get('/rules/material-checklist', {
    params: { scenario, includeDrafts, ...(leaseSegment ? { leaseSegment } : {}) }
  }).then(r => r.data)

// 全量巡检：leaseSegment 限定租赁条线（不传表示两条线都扫）
export const runInspection = (scenario, leaseSegment) =>
  http.post('/inspections', null, { params: { scenario, ...(leaseSegment ? { leaseSegment } : {}) } }).then(r => r.data)
export const listInspections = () => http.get('/inspections').then(r => r.data)
export const getInspection = (id) => http.get(`/inspections/${id}`).then(r => r.data)

// 风险事件
export const getRiskEvents = (params) => http.get('/risk-events', { params }).then(r => r.data)
export const updateRiskStatus = (id, status) => http.put(`/risk-events/${id}/status`, null, { params: { status } }).then(r => r.data)

// 工单
export const getTickets = (params) => http.get('/tickets', { params }).then(r => r.data)
export const getTicketStats = () => http.get('/tickets/stats').then(r => r.data)
export const createTicket = (t) => http.post('/tickets', t).then(r => r.data)
export const ticketTransition = (id, action, operator, comment) =>
  http.post(`/tickets/${id}/transition`, null, { params: { action, operator, comment } }).then(r => r.data)

// Agent
export const analyze = (riskEventId) => http.post(`/agent/analyze/${riskEventId}`).then(r => r.data)
export const listAnalyze = (riskEventId) => http.get('/agent/analyze', { params: { riskEventId } }).then(r => r.data)
export const approveAnalyze = (id, approved, operator) =>
  http.post(`/agent/analyze/${id}/approve`, null, { params: { approved, operator } }).then(r => r.data)
export const chat = (question, conversationId) =>
  http.post('/agent/chat', { question, conversationId }).then(r => r.data)
export const getConversations = () => http.get('/agent/conversations').then(r => r.data)
export const getMessages = (id) => http.get(`/agent/conversations/${id}/messages`).then(r => r.data)
export const renameConversation = (id, title) => http.patch(`/agent/conversations/${id}`, { title }).then(r => r.data)
export const deleteConversation = (id) => http.delete(`/agent/conversations/${id}`)

// 评测工作台（/api/eval）
// 说明：档位/实验配置是「数据」，不要在前端硬编码 E1–E6。
// experimentCodes / llmProviderIds 传空数组 = 后端按 NULL 处理 = 全部（动态解析），
// 所以这里不是"全选后提交"，而是明确传 [] 让后端保留动态语义。
export const getEvalTiers = (includeDisabled) => http.get('/eval/tiers', { params: { includeDisabled } }).then(r => r.data)
export const getEvalTier = (id) => http.get(`/eval/tiers/${id}`).then(r => r.data)
export const createEvalTier = (body) => http.post('/eval/tiers', body).then(r => r.data)
export const updateEvalTier = (id, body) => http.put(`/eval/tiers/${id}`, body).then(r => r.data)
export const deleteEvalTier = (id) => http.delete(`/eval/tiers/${id}`).then(r => r.data)
export const getEvalTierEffective = (id) => http.get(`/eval/tiers/${id}/effective`).then(r => r.data)

export const getEvalExperiments = () => http.get('/eval/experiments').then(r => r.data)
export const getEvalExperiment = (id) => http.get(`/eval/experiments/${id}`).then(r => r.data)
export const createEvalExperiment = (body) => http.post('/eval/experiments', body).then(r => r.data)
export const updateEvalExperiment = (id, body) => http.put(`/eval/experiments/${id}`, body).then(r => r.data)
export const deleteEvalExperiment = (id) => http.delete(`/eval/experiments/${id}`).then(r => r.data)
// grid 只接受已保存的实验 id（后端按 id 读配置再展开），无"按请求体预览"端点
export const getEvalGrid = (id, strict) => http.get(`/eval/experiments/${id}/grid`, { params: { strict } }).then(r => r.data)

export const getEvalRuns = () => http.get('/eval/runs').then(r => r.data)
export const getEvalRun = (id) => http.get(`/eval/runs/${id}`).then(r => r.data)
export const startEvalRun = (experimentId) => http.post('/eval/runs', { experimentId }).then(r => r.data)
export const getEvalRunCases = (id) => http.get(`/eval/runs/${id}/cases`).then(r => r.data)
export const getEvalRunReport = (id) => http.get(`/eval/runs/${id}/report`).then(r => r.data)
export const cancelEvalRun = (id) => http.post(`/eval/runs/${id}/cancel`).then(r => r.data)

export const getReviewDocuments = (stage) => http.get('/review/documents', { params: { stage } }).then(r => r.data)
export const getDocumentTree = (stage) => http.get('/review/documents/tree', { params: { stage } }).then(r => r.data)
export const createDocumentCategory = (name) => http.post('/review/documents/categories', { name }).then(r => r.data)
export const renameDocumentCategory = (id, name) => http.put(`/review/documents/categories/${id}`, { name }).then(r => r.data)
export const deleteDocumentCategory = (id) => http.delete(`/review/documents/categories/${id}`)
export const createDocumentLibrary = (body) => http.post('/review/documents/libraries', body).then(r => r.data)
export const renameDocumentLibrary = (id, name) => http.put(`/review/documents/libraries/${id}`, { name }).then(r => r.data)
export const deleteDocumentLibrary = (id) => http.delete(`/review/documents/libraries/${id}`)
export const promoteReviewDocument = (id) => http.post(`/review/documents/${id}/formal`).then(r => r.data)
export const getReviewScenarios = () => http.get('/review/scenarios').then(r => r.data)
export const createReviewScenario = (body) => http.post('/review/scenarios', body).then(r => r.data)
export const updateReviewScenario = (id, body) => http.put(`/review/scenarios/${id}`, body).then(r => r.data)
export const deleteReviewScenario = (id) => http.delete(`/review/scenarios/${id}`)
export const getOntology = () => http.get('/ontology').then(r => r.data)
export const getOntologyTree = () => http.get('/ontology/tree').then(r => r.data)
export const createOntologyCategory = (name) => http.post('/ontology/categories', { name }).then(r => r.data)
export const renameOntologyCategory = (id, name) => http.put(`/ontology/categories/${id}`, { name }).then(r => r.data)
export const deleteOntologyCategory = (id) => http.delete(`/ontology/categories/${id}`)
export const createOntologyLibrary = (body) => http.post('/ontology/libraries', body).then(r => r.data)
export const getReviewDocument = (id) => http.get(`/review/documents/${id}`).then(r => r.data)
export const createReviewDocument = (body) => http.post('/review/documents', body).then(r => r.data)
export const updateReviewDocument = (id, body) => http.put(`/review/documents/${id}`, body).then(r => r.data)
export const deleteReviewDocument = (id) => http.delete(`/review/documents/${id}`)
export const extractLeaseDocument = (id) => http.post(`/review/documents/${id}/extract`).then(r => r.data)
export const getLeaseExtractStatus = (id) => http.get(`/review/documents/${id}/extract/status`).then(r => r.data)
export const uploadReviewFile = (id, form) => http.post(`/review/documents/${id}/files`, form).then(r => r.data)
export const downloadReviewFile = (id, fileId) => http.get(`/review/documents/${id}/files/${fileId}`, { responseType: 'blob' }).then(r => r.data)
export const deleteReviewFile = (id, fileId) => http.delete(`/review/documents/${id}/files/${fileId}`)
export const addReviewRecord = (id, body) => http.post(`/review/documents/${id}/records`, body).then(r => r.data)
export const auditReviewDocument = (id) => http.post(`/review/documents/${id}/audit`).then(r => r.data)

/** 审核过程按步骤推送。onStep 收到每一步；返回最终结论。接口不可用时退回一次性审核。 */
export async function auditReviewDocumentStream(id, onStep) {
  const res = await fetch(`/api/review/documents/${id}/audit/stream`, {
    method: 'POST',
    headers: {
      'X-User-Id': localStorage.getItem('pcm-user-id') || '1',
      Accept: 'text/event-stream'
    }
  })
  if (res.status === 404) {
    return auditReviewDocument(id)
  }
  if (!res.ok || !res.body) {
    let message = '审核失败'
    try {
      const body = await res.json()
      if (body?.message) message = body.message
    } catch { /* 保留默认提示 */ }
    throw new Error(message)
  }
  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buf = ''
  let result = null
  let paced = false
  while (true) {
    const { value, done } = await reader.read()
    if (done) break
    buf += decoder.decode(value, { stream: true })
    const chunks = buf.split('\n\n')
    buf = chunks.pop() || ''
    const events = chunks.map(parseAuditEvent).filter(Boolean)
    for (const parsed of events) {
      if (parsed.name === 'step' && parsed.data) {
        if (paced) await waitAuditStep()
        paced = true
        onStep(parsed.data)
      }
      if (parsed.name === 'done') result = parsed.data
      if (parsed.name === 'error') throw new Error(parsed.data?.message || '审核失败')
    }
    paced = false
  }
  if (result == null) throw new Error('审核没有返回结果')
  return result
}

function waitAuditStep() {
  return new Promise(resolve => setTimeout(resolve, 280))
}

function parseAuditEvent(chunk) {
  const lines = chunk.split('\n').filter(line => line && !line.startsWith(':'))
  let name = 'message'
  const data = []
  for (const line of lines) {
    if (line.startsWith('event:')) name = line.slice(6).trim()
    else if (line.startsWith('data:')) data.push(line.slice(5).trim())
  }
  if (!data.length) return null
  try {
    return { name, data: JSON.parse(data.join('\n')) }
  } catch {
    return null
  }
}
export const getReviewRecords = (type) => http.get('/review/records', { params: { type } }).then(r => r.data)
export const getRecordDecisionView = (recordId) => http.get(`/review/records/${recordId}/decision-view`).then(r => r.data)
