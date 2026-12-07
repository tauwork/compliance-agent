<template>
  <div class="assist">
    <div class="ai-head">
      <div>
        <h2 class="pt">AI工作台</h2>
        <p class="pdesc">政策条款级问答，答案可溯源到知识库原文；不替代合规定性，复杂问题转合规部门人工确认。</p>
      </div>
      <el-button @click="router.push('/eval')">评测工作台</el-button>
    </div>

    <el-card shadow="never" :body-style="{ padding: '0' }" class="panel">
      <div class="layout">
        <!-- 左栏：历史会话 -->
        <aside class="side">
          <div class="side-top">
            <el-button type="primary" size="small" class="newbtn" @click="newChat">+ 新建对话</el-button>
          </div>
          <div class="convlist" :class="{ 'is-empty': !conversations.length }">
            <div v-for="c in conversations" :key="c.id" class="conv" :class="{ active: c.id === activeId }"
                 @click="openConv(c.id)">
              <div class="conv-row">
                <span class="conv-title">{{ c.title }}</span>
                <svg class="del" viewBox="0 0 24 24" aria-label="删除会话" @click.stop="removeConv(c)">
                  <path d="M6 7h12M10 7V5h4v2M8 7l1 13h6l1-13M11 11v6M13 11v6" />
                </svg>
              </div>
              <div class="conv-meta">
                <span>{{ relTime(c.updatedAt) }}</span>
                <span>{{ c.messageCount || 0 }} 条</span>
              </div>
            </div>
            <div v-if="!conversations.length" class="empty">暂无历史对话</div>
          </div>
        </aside>

        <!-- 右栏：当前会话 -->
        <section class="main">
          <header class="head">
            <span class="ctitle">{{ currentTitle }}</span>
            <span class="user">当前用户：{{ session.user?.displayName || '-' }}</span>
          </header>

          <div ref="chatBox" class="chat">
            <div v-if="!messages.length" class="welcome">
              <div class="welcome-inner">
                <div class="welcome-mark">合</div>
                <div class="welcome-t">您好，我是政策合规助手</div>
                <div class="welcome-d">可就三资政策条款提问，回答将附依据条款原文</div>
                <div class="quicks">
                  <button v-for="q in quicks" :key="q" class="quick" @click="ask(q)">{{ q }}</button>
                </div>
              </div>
            </div>

            <div v-for="(m, i) in messages" :key="i" class="msg" :class="m.role">
              <div class="av">{{ m.role === 'user' ? '问' : '答' }}</div>
              <div class="bb">
                <div v-if="m.mode === 'no-hit'" class="nohit">{{ m.text }}</div>
                <div v-else-if="m.role === 'assistant'" class="txt">
                  <template v-for="(seg, si) in splitRefs(m.text)" :key="si">
                    <span v-if="seg.type === 'text'">{{ seg.text }}</span>
                    <button v-else type="button" class="cite" :class="{ active: m.flash === seg.n }"
                            @click="jumpToSource(m, seg.n, $event)">[{{ seg.n }}]</button>
                  </template>
                </div>
                <div v-else class="txt">{{ m.text }}</div>

                <div v-if="m.mode !== 'no-hit' && m.sources?.length" class="src">
                  <button class="src-head" @click="m.open = !m.open">
                    <span class="src-k">依据条款</span>
                    <span class="src-n">{{ m.sources.length }}</span>
                    <span class="src-hint">{{ m.open ? '收起' : '展开' }}</span>
                    <svg class="src-arrow" :class="{ open: m.open }" viewBox="0 0 24 24" aria-hidden="true">
                      <path d="M9 6l6 6-6 6" />
                    </svg>
                  </button>
                  <div v-show="m.open" class="src-list">
                    <div v-for="(s, j) in m.sources" :key="j" class="src-item"
                         :class="{ flash: m.flash === srcIndex(s, j) }" :data-idx="srcIndex(s, j)">
                      <span class="src-idx">{{ srcIndex(s, j) }}</span>
                      <div class="src-body">
                        <div class="src-t">《{{ s.policy }}》{{ sourceLabel(s) }}<span v-if="s.page" class="src-p"> · P{{ s.page }}</span></div>
                        <div class="src-c">{{ brief(s.content) }}</div>
                      </div>
                    </div>
                  </div>
                </div>

                <div v-if="m.mode" class="mode">{{ modeLabel(m.mode) }}</div>
              </div>
            </div>
          </div>

          <div class="inputbar">
            <div class="inputbox">
              <el-input v-model="question" placeholder="输入问题，回车发送" @keyup.enter="ask()" />
              <el-button type="primary" class="send" :loading="loading" :disabled="loading" @click="ask()">
                {{ loading ? '思考中…' : '发送' }}
              </el-button>
            </div>
          </div>
        </section>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { chat, getConversations, getMessages, deleteConversation } from '../api'
import { session } from '../session'

const router = useRouter()
const conversations = ref([])
const messages = ref([])
const activeId = ref(null)
const question = ref('')
const loading = ref(false)
const chatBox = ref(null)
// 会话加载序号：新建对话/切换会话后，丢弃迟到的旧请求结果，避免 activeId 被写回
let convLoadSeq = 0
const quicks = ['资产转让什么情况下可以不进场交易？', '评估报告能用多久？', '挂牌价可以低于评估值吗？', '处置立项需要哪些决策要件？']

const currentTitle = computed(() => conversations.value.find(c => c.id === activeId.value)?.title || '新对话')

function brief(text) {
  const s = text || ''
  return s.length > 72 ? s.slice(0, 72) + '…' : s
}

/** 把回答切成普通文本与 [n] 引用标记，前端只认方括号数字 */
function splitRefs(text) {
  const source = text || ''
  const out = []
  const re = /\[(\d+)\]/g
  let last = 0
  let m
  while ((m = re.exec(source))) {
    if (m.index > last) out.push({ type: 'text', text: source.slice(last, m.index) })
    out.push({ type: 'ref', n: Number(m[1]) })
    last = re.lastIndex
  }
  if (last < source.length) out.push({ type: 'text', text: source.slice(last) })
  return out
}

/** 旧消息没有 index，按数组下标兜底 */
function srcIndex(s, j) {
  return s && s.index != null ? s.index : j + 1
}

/** 依据标题：第X条（第n部分/表格），无父条款时显示前言/表格/段落 */
function sourceLabel(s) {
  if (!s) return ''
  const heading = s.heading ? '：' + s.heading : ''
  if (s.unitType === 'qa') return s.clauseNo ? s.clauseNo + '（问答）' : '问答'
  if (s.clauseNo) {
    let label = s.clauseNo
    if (s.partNo > 1) label += `（第${s.partNo}部分）`
    if (s.unitType === 'table') label += '（表格）'
    return label
  }
  if (s.unitType === 'table') return '表格' + heading
  if (s.unitType === 'preamble') return '前言'
  if (s.unitType === 'paragraph') return '段落' + heading
  if (s.unitType === 'qa') return '问答'
  return ''
}

function modeLabel(mode) {
  if (mode === 'deepseek') return 'DeepSeek 生成'
  if (mode === 'no-hit') return '未检索到依据'
  return '条款原文直接作答（降级模式）'
}

/** 点击 [n]：展开依据条，滚动到对应条目并短暂高亮 */
function jumpToSource(m, n, ev) {
  if (!m.sources?.length) return
  m.open = true
  nextTick(() => {
    const root = ev?.currentTarget?.closest('.bb')
    const el = root?.querySelector('.src-item[data-idx="' + n + '"]')
    if (!el) return
    el.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
    m.flash = n
    setTimeout(() => {
      if (m.flash === n) m.flash = null
    }, 1400)
  })
}

function parseSources(raw) {
  if (!raw) return []
  try {
    const arr = JSON.parse(raw)
    return Array.isArray(arr) ? arr : []
  } catch (e) {
    return []
  }
}

function pad(n) {
  return String(n).padStart(2, '0')
}

/** 今天显示 HH:mm，昨天显示“昨天”，更早显示 MM-DD */
function relTime(s) {
  if (!s) return ''
  const d = new Date(s)
  if (isNaN(d.getTime())) return ''
  const now = new Date()
  if (d.toDateString() === now.toDateString()) return pad(d.getHours()) + ':' + pad(d.getMinutes())
  const y = new Date(now)
  y.setDate(now.getDate() - 1)
  if (d.toDateString() === y.toDateString()) return '昨天'
  return pad(d.getMonth() + 1) + '-' + pad(d.getDate())
}

function toBubbles(rows) {
  return rows.map(r => {
    const sources = parseSources(r.sources)
    // 依据条款：3 条以内直接展开，多了默认收起，避免长列表把气泡撑满
    return { role: r.role, text: r.content, sources, open: sources.length <= 3, mode: r.mode, flash: null }
  })
}

async function scrollBottom() {
  await nextTick()
  if (chatBox.value) chatBox.value.scrollTop = chatBox.value.scrollHeight
}

/** 只刷新列表，不动当前选中（发送后标题/时间会变） */
async function loadList() {
  conversations.value = await getConversations()
}

/** 首次进入 / 切换用户：只拉会话列表，默认停在「新对话」，不自动恢复最近会话 */
async function initList() {
  const seq = ++convLoadSeq
  await loadList()
  if (seq !== convLoadSeq) return
  activeId.value = null
  messages.value = []
}

async function openConv(id) {
  const seq = ++convLoadSeq
  activeId.value = id
  const rows = await getMessages(id)
  if (seq !== convLoadSeq) return
  messages.value = toBubbles(rows)
  await scrollBottom()
}

function newChat() {
  convLoadSeq++
  activeId.value = null
  messages.value = []
  question.value = ''
}

async function removeConv(c) {
  try {
    await ElMessageBox.confirm('删除后该会话不再出现在历史列表中，确定删除？', '删除会话', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning'
    })
  } catch (e) {
    return
  }
  await deleteConversation(c.id)
  const wasActive = c.id === activeId.value
  await loadList()
  if (wasActive) {
    if (conversations.value.length) await openConv(conversations.value[0].id)
    else newChat()
  }
  ElMessage.success('已删除')
}

async function ask(q) {
  const text = (q || question.value || '').trim()
  if (!text || loading.value) return
  question.value = ''
  messages.value.push({ role: 'user', text })
  loading.value = true
  const seq = ++convLoadSeq
  await scrollBottom()
  try {
    // activeId 为空时由后端新建会话，返回的 conversationId 成为当前会话
    const r = await chat(text, activeId.value || undefined)
    if (seq !== convLoadSeq) return
    if (r.conversationId) activeId.value = r.conversationId
    const src = r.sources || []
    messages.value.push({ role: 'assistant', text: r.answer, sources: src, open: src.length <= 3, mode: r.mode, flash: null })
    await loadList() // 标题由首问生成、时间已更新
  } catch (e) {
    if (seq === convLoadSeq) {
      messages.value.push({ role: 'assistant', text: '查询失败：' + (e.response?.data?.message || e.message) })
    }
  } finally {
    loading.value = false
    if (seq === convLoadSeq) await scrollBottom()
  }
}

onMounted(initList)

// App.vue 的用户切换不会重挂组件，必须在这里监听 userId 清空并重拉
watch(() => session.user?.id, () => {
  newChat()
  conversations.value = []
  initList()
})
</script>

<style scoped>
/* 高度接管视口：标题区之下整块铺满，输入框不再被挤到屏幕外 */
.assist { max-width: 1100px; height: calc(100vh - 96px); display: flex; flex-direction: column; }
.ai-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; }
.assist .pt { margin: 0 0 4px; }
.assist .pdesc { margin: 0 0 14px; }
.panel { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.panel :deep(.el-card__body) { flex: 1; min-height: 0; display: flex; }
.layout { flex: 1; min-height: 0; display: flex; }

/* 左栏 */
.side { width: 200px; flex: none; border-right: 1px solid #e4e9f1; background: #fafbfd;
  display: flex; flex-direction: column; min-height: 0; }
.side-top { padding: 12px 12px 10px; }
.newbtn { width: 100%; height: 32px; font-weight: 500; }
.convlist { flex: 1; overflow-y: auto; padding: 2px 8px 8px; }
.convlist::-webkit-scrollbar { width: 5px; }
.convlist::-webkit-scrollbar-thumb { background: #dbe2ec; border-radius: 3px; }
.convlist.is-empty { display: flex; align-items: center; justify-content: center; }
.conv { position: relative; padding: 7px 9px; border-radius: 7px; cursor: pointer; margin-bottom: 1px; }
.conv:hover { background: #f0f3f8; }
.conv.active { background: #eaeef4; }
.conv.active::before { content: ''; position: absolute; left: 0; top: 9px; bottom: 9px; width: 2px;
  border-radius: 2px; background: #2C75B8; }
.conv-row { display: flex; align-items: center; gap: 6px; }
.conv-title { flex: 1; min-width: 0; font-size: 13px; line-height: 1.5; color: #0A1B33;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.conv-meta { display: flex; justify-content: space-between; font-size: 11px; color: #9aa7b8;
  margin-top: 2px; padding-left: 1px; }
.del { width: 13px; height: 13px; flex: none; stroke: #9aa7b8; fill: none; stroke-width: 1.6;
  stroke-linecap: round; stroke-linejoin: round; opacity: 0; transition: opacity .15s; cursor: pointer; }
.conv:hover .del { opacity: 1; }
.del:hover { stroke: #c0392b; }
.empty { padding: 22px 6px; text-align: center; font-size: 12px; color: #9aa7b8; line-height: 1.7; }

/* 右栏 */
.main { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; background: #fff; }
.head { display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 11px 18px; border-bottom: 1px solid #e4e9f1; }
.ctitle { font-size: 14px; font-weight: 600; color: #0A1B33; white-space: nowrap; overflow: hidden;
  text-overflow: ellipsis; }
.user { font-size: 12px; color: #8b97a8; flex: none; }

.chat { flex: 1; min-height: 0; overflow-y: auto; padding: 18px 18px 6px; background: #fff; }
.chat::-webkit-scrollbar { width: 6px; }
.chat::-webkit-scrollbar-thumb { background: #dbe2ec; border-radius: 3px; }

.msg { display: flex; gap: 10px; margin-bottom: 18px; }
.msg.user { flex-direction: row-reverse; }
.msg .av { width: 30px; height: 30px; border-radius: 50%; flex: none; display: flex; align-items: center;
  justify-content: center; font-size: 12px; font-weight: 700; }
.msg.user .av { background: #0A1B33; color: #fff; }
.msg.assistant .av { background: #eaf2fc; color: #2C75B8; }
.msg .bb { max-width: min(660px, 78%); padding: 11px 14px; font-size: 13.5px; line-height: 1.75;
  background: #fff; border: 1px solid #e6ebf2; border-radius: 2px 10px 10px 10px; }
.msg.user .bb { background: #0A1B33; border-color: #0A1B33; color: #fff;
  border-radius: 10px 2px 10px 10px; }
.txt { white-space: pre-wrap; word-break: break-word; }
.cite { display: inline; margin: 0 1px; padding: 0 2px; border: none; border-radius: 3px;
  background: transparent; color: #2C75B8; font: inherit; line-height: 1; cursor: pointer;
  vertical-align: baseline; }
.cite:hover { background: #eaf2fc; }
.cite.active { background: #2C75B8; color: #fff; }
.nohit { margin-top: 8px; padding: 6px 10px; border-radius: 6px; background: #f6f7f9;
  color: #8b97a8; font-size: 12px; }

/* 依据条款：卡片式折叠，默认收起只显示条数 */
.src { margin-top: 10px; border: 1px solid #e9eef5; border-radius: 8px; background: #fafbfd;
  overflow: hidden; }
.src-head { display: flex; align-items: center; gap: 6px; width: 100%; padding: 7px 10px;
  border: none; background: transparent; cursor: pointer; font-family: inherit; text-align: left; }
.src-head:hover { background: #f4f7fb; }
.src-k { font-size: 12.5px; color: #3e4e63; font-weight: 600; }
.src-n { min-width: 18px; height: 18px; padding: 0 5px; border-radius: 9px; background: #E6F1FB;
  color: #2C75B8; font-size: 11px; font-weight: 600; display: inline-flex; align-items: center;
  justify-content: center; }
.src-hint { margin-left: auto; font-size: 11.5px; color: #9aa7b8; }
.src-arrow { width: 12px; height: 12px; stroke: #9aa7b8; fill: none; stroke-width: 2;
  stroke-linecap: round; stroke-linejoin: round; transition: transform .18s; }
.src-arrow.open { transform: rotate(90deg); }
.src-list { padding: 0 10px 8px; }
.src-item { display: flex; gap: 8px; padding: 7px 0; border-top: 1px solid #eef1f6;
  transition: background .2s, box-shadow .2s; }
.src-item.flash { background: #fff7e6; box-shadow: inset 2px 0 0 #e6a23c; }
.src-idx { flex: none; width: 16px; height: 16px; margin-top: 2px; border-radius: 4px; background: #eef3f9;
  color: #6d7d92; font-size: 10.5px; display: inline-flex; align-items: center; justify-content: center; }
.src-body { min-width: 0; }
.src-t { font-size: 12.5px; color: #2C75B8; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.src-p { color: #9aa7b8; font-weight: 400; }
.src-c { font-size: 12px; color: #6d7d92; line-height: 1.65; margin-top: 1px; }
.mode { margin-top: 8px; font-size: 11px; color: #9aa7b8; }

/* 空状态：垂直居中，让留白成为呼吸而不是空缺 */
.welcome { height: 100%; display: flex; align-items: center; justify-content: center; padding: 8px 0 40px; }
.welcome-inner { max-width: 560px; text-align: center; }
.welcome-mark { width: 40px; height: 40px; margin: 0 auto 14px; border-radius: 11px; color: #fff;
  font-weight: 700; display: flex; align-items: center; justify-content: center;
  background: linear-gradient(160deg, #2f6fbe, #173e72); }
.welcome-t { font-size: 16px; font-weight: 600; color: #0A1B33; }
.welcome-d { font-size: 13px; color: #6d7d92; margin: 8px 0 18px; line-height: 1.7; }
.quicks { display: flex; gap: 8px; flex-wrap: wrap; justify-content: center; }
.quick { padding: 7px 12px; border: 1px solid #e4e9f1; border-radius: 16px; background: #fff;
  font-family: inherit; font-size: 12.5px; color: #3e4e63; cursor: pointer; transition: all .15s; }
.quick:hover { border-color: #b9d2ea; background: #f5f9fe; color: #2C75B8; }

/* 输入区：独立圆角容器 */
.inputbar { padding: 10px 16px 14px; border-top: 1px solid #eef1f6; background: #fff; }
.inputbox { display: flex; align-items: center; gap: 8px; padding: 3px 6px 3px 12px;
  border: 1px solid #e4e9f1; border-radius: 10px; background: #fbfcfe;
  transition: border-color .15s, box-shadow .15s, background .15s; }
.inputbox:focus-within { border-color: #2C75B8; background: #fff; box-shadow: 0 0 0 3px rgba(44, 117, 184, .08); }
.inputbox :deep(.el-input) { flex: 1; }
.inputbox :deep(.el-input__wrapper) { box-shadow: none !important; background: transparent; padding: 0; }
.inputbox :deep(.el-input__inner) { height: 34px; font-size: 13.5px; }
.send { min-width: 76px; height: 34px; }
</style>
