<template>
  <div class="lease-form">
    <div v-if="mode === 'view'" class="sheet">
      <section class="block">
        <h3>交易信息</h3>
        <dl class="grid">
          <div><dt>交易类型</dt><dd>{{ show(form.tradeType) }}</dd></div>
          <div><dt>申请日期</dt><dd>{{ show(form.applyDate) }}</dd></div>
          <div class="wide"><dt>是否上交易平台</dt><dd>{{ show(form.onExchange) }}</dd></div>
          <div><dt>交易方式</dt><dd>{{ show(tradeMethodLabel(form.leaseTradeMethod)) }}</dd></div>
          <div><dt>单一来源例外证明</dt><dd>{{ show(supportLabel(form.singleSourceSupport)) }}</dd></div>
          <div><dt>直接协议例外证明</dt><dd>{{ show(supportLabel(form.directAgreementSupport)) }}</dd></div>
        </dl>
      </section>
      <section class="block">
        <h3>政策适用</h3>
        <dl class="grid">
          <div><dt>申报主体类型</dt><dd>{{ show(subjectTypeLabel(form.subjectType)) }}</dd></div>
          <div><dt>所在地域</dt><dd>{{ show(form.jurisdiction) }}</dd></div>
          <div><dt>物业范围</dt><dd>{{ show(propertyScopeLabel(form.propertyScope)) }}</dd></div>
        </dl>
      </section>
      <section class="block">
        <h3>甲方信息</h3>
        <el-table :data="form.partiesA" size="small" empty-text="暂无甲方">
          <el-table-column prop="partyType" label="甲方类型" min-width="100" />
          <el-table-column prop="name" label="甲方名称" min-width="160" />
          <el-table-column prop="creditCode" label="统一社会信用代码/证件号码" min-width="180" />
          <el-table-column prop="principal" label="甲方负责人" min-width="110" />
          <el-table-column prop="phone" label="负责人电话" min-width="120" />
        </el-table>
      </section>
      <section class="block">
        <h3>乙方信息</h3>
        <el-table :data="form.partiesB" size="small" empty-text="暂无乙方">
          <el-table-column prop="partyType" label="乙方类型" min-width="100" />
          <el-table-column prop="name" label="乙方" min-width="140" />
          <el-table-column prop="idType" label="证件类型" min-width="110" />
          <el-table-column prop="idNo" label="证件号码" min-width="150" />
          <el-table-column prop="phone" label="联系电话" min-width="120" />
        </el-table>
      </section>
      <section class="block">
        <h3>丙方信息</h3>
        <el-table :data="form.partiesC" size="small" empty-text="暂无丙方">
          <el-table-column prop="name" label="丙方" min-width="140" />
          <el-table-column prop="idType" label="证件类型" min-width="110" />
          <el-table-column prop="idNo" label="证件号码" min-width="150" />
          <el-table-column prop="phone" label="联系电话" min-width="120" />
        </el-table>
      </section>
      <section class="block">
        <h3>租赁信息</h3>
        <dl class="grid">
          <div class="wide"><dt>合同编号</dt><dd>{{ show(form.contractNo) }}</dd></div>
          <div><dt>是否续租</dt><dd>{{ show(renewalLabel(form.isRenewal)) }}</dd></div>
          <div><dt>签约类型</dt><dd>{{ show(form.signType) }}</dd></div>
          <div><dt>物业选择方式</dt><dd>{{ show(form.propertyPick) }}</dd></div>
          <div class="wide"><dt>物业名称</dt><dd>{{ show(form.propertyName) }}</dd></div>
          <div class="wide"><dt>承租方通讯地址</dt><dd>{{ show(form.tenantAddress) }}</dd></div>
          <div><dt>出租面积</dt><dd>{{ show(form.leaseArea, '㎡') }}</dd></div>
          <div><dt>房屋权属情况</dt><dd>{{ show(form.ownership) }}</dd></div>
          <div><dt>指导价</dt><dd>{{ show(form.guidePrice, '元/㎡') }}</dd></div>
          <div><dt>租金类型</dt><dd>{{ show(form.rentType) }}</dd></div>
          <div><dt>是否拆分租金单价</dt><dd>{{ show(form.splitUnitPrice) }}</dd></div>
          <div><dt>租赁起始日期</dt><dd>{{ show(form.leaseStart) }}</dd></div>
          <div><dt>租赁截止日期</dt><dd>{{ show(form.leaseEnd) }}</dd></div>
          <div><dt>租金单价是否递增</dt><dd>{{ show(form.rentIncrease) }}</dd></div>
          <div><dt>免租期限</dt><dd>{{ show(form.freePeriod) }}</dd></div>
          <div><dt>押金金额</dt><dd>{{ show(form.deposit, '元') }}</dd></div>
          <div><dt>房屋租赁用途</dt><dd>{{ show(form.purpose) }}</dd></div>
          <div><dt>水费</dt><dd>{{ show(form.waterFee, '元/吨') }}</dd></div>
          <div><dt>电费</dt><dd>{{ show(form.electricFee, '元/度') }}</dd></div>
          <div><dt>燃气费</dt><dd>{{ show(form.gasFee, '元/m³') }}</dd></div>
          <div><dt>物业管理费</dt><dd>{{ show(form.propertyFee, '元/㎡/月') }}</dd></div>
          <div class="wide"><dt>其他</dt><dd>{{ show(form.otherFee) }}</dd></div>
          <div class="wide"><dt>备注</dt><dd>{{ show(form.remark) }}</dd></div>
        </dl>
      </section>
    </div>

    <el-form v-else-if="mode === 'edit'" class="edit-sheet" label-position="top">
      <section class="block">
        <h3>交易信息</h3>
        <div class="fields">
          <el-form-item label="交易类型" required>
            <el-input v-model="form.tradeType" />
          </el-form-item>
          <el-form-item label="申请日期" required>
            <el-date-picker v-model="form.applyDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
          </el-form-item>
          <el-form-item class="wide" label="是否上交易平台" required>
            <el-select v-model="form.onExchange" style="width: 100%">
              <el-option label="是" value="是" />
              <el-option label="否" value="否" />
              <el-option label="未达到规模无需上平台" value="未达到规模无需上平台" />
            </el-select>
          </el-form-item>
          <el-form-item label="是否续租" required>
            <el-radio-group v-model="form.isRenewal">
              <el-radio :value="true">续租</el-radio>
              <el-radio :value="false">新签</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="交易方式">
            <el-select v-model="form.leaseTradeMethod" clearable style="width: 100%">
              <el-option label="公开招标" value="OPEN_BIDDING" />
              <el-option label="竞价" value="AUCTION" />
              <el-option label="竞争性谈判" value="COMPETITIVE_NEGOTIATION" />
              <el-option label="单一来源谈判" value="SINGLE_SOURCE_NEGOTIATION" />
              <el-option label="直接协议" value="DIRECT_AGREEMENT" />
              <el-option label="其他法定方式" value="OTHER" />
            </el-select>
          </el-form-item>
          <el-form-item label="单一来源例外证明">
            <el-select v-model="form.singleSourceSupport" clearable style="width: 100%">
              <el-option label="已提供" value="COMPLETE" />
              <el-option label="未提供" value="MISSING" />
            </el-select>
          </el-form-item>
          <el-form-item label="直接协议例外证明">
            <el-select v-model="form.directAgreementSupport" clearable style="width: 100%">
              <el-option label="已提供" value="COMPLETE" />
              <el-option label="未提供" value="MISSING" />
            </el-select>
          </el-form-item>
        </div>
      </section>

      <section class="block">
        <h3>政策适用</h3>
        <div class="fields">
          <el-form-item label="申报主体类型">
            <el-select v-model="form.subjectType" clearable placeholder="用于判定政策是否适用" style="width: 100%">
              <el-option label="行政事业单位" value="GOVERNMENT_UNIT" />
              <el-option label="集体企业" value="COLLECTIVE_ENTERPRISE" />
            </el-select>
          </el-form-item>
          <el-form-item label="所在地域">
            <el-input v-model="form.jurisdiction" placeholder="如 南山区" />
          </el-form-item>
          <el-form-item label="物业范围">
            <el-select v-model="form.propertyScope" clearable placeholder="用于判定政策是否适用" style="width: 100%">
              <el-option label="政府物业" value="GOVERNMENT_PROPERTY" />
              <el-option label="集体物业" value="COLLECTIVE_PROPERTY" />
            </el-select>
          </el-form-item>
        </div>
      </section>

      <section class="block">
        <h3 class="with-action">甲方信息 <el-button link type="primary" @click="addParty('partiesA')">＋ 添加甲方</el-button></h3>
      <el-table :data="form.partiesA" size="small" empty-text="暂无数据">
        <el-table-column label="甲方类型" min-width="110">
          <template #default="{ row }"><el-input v-model="row.partyType" /></template>
        </el-table-column>
        <el-table-column label="甲方名称" min-width="140">
          <template #default="{ row }"><el-input v-model="row.name" /></template>
        </el-table-column>
        <el-table-column label="统一社会信用代码/证件号码" min-width="180">
          <template #default="{ row }"><el-input v-model="row.creditCode" /></template>
        </el-table-column>
        <el-table-column label="甲方负责人" min-width="110">
          <template #default="{ row }"><el-input v-model="row.principal" /></template>
        </el-table-column>
        <el-table-column label="负责人电话" min-width="120">
          <template #default="{ row }"><el-input v-model="row.phone" /></template>
        </el-table-column>
        <el-table-column label="操作" width="70">
          <template #default="{ $index }"><el-button link type="danger" @click="form.partiesA.splice($index, 1)">删除</el-button></template>
        </el-table-column>
      </el-table>
      </section>

      <section class="block">
        <h3 class="with-action">乙方信息 <el-button link type="primary" @click="addParty('partiesB')">＋ 添加乙方</el-button></h3>
      <el-table :data="form.partiesB" size="small" empty-text="暂无数据">
        <el-table-column label="乙方类型" min-width="110">
          <template #default="{ row }"><el-input v-model="row.partyType" /></template>
        </el-table-column>
        <el-table-column label="乙方" min-width="140">
          <template #default="{ row }"><el-input v-model="row.name" /></template>
        </el-table-column>
        <el-table-column label="乙方证件类型" min-width="120">
          <template #default="{ row }"><el-input v-model="row.idType" /></template>
        </el-table-column>
        <el-table-column label="乙方证件号码" min-width="150">
          <template #default="{ row }"><el-input v-model="row.idNo" /></template>
        </el-table-column>
        <el-table-column label="联系电话" min-width="120">
          <template #default="{ row }"><el-input v-model="row.phone" /></template>
        </el-table-column>
        <el-table-column label="操作" width="70">
          <template #default="{ $index }"><el-button link type="danger" @click="form.partiesB.splice($index, 1)">删除</el-button></template>
        </el-table-column>
      </el-table>
      </section>

      <section class="block">
        <h3 class="with-action">丙方信息 <el-button link type="primary" @click="addParty('partiesC')">＋ 添加丙方</el-button></h3>
      <el-table :data="form.partiesC" size="small" empty-text="暂无数据">
        <el-table-column label="丙方" min-width="140">
          <template #default="{ row }"><el-input v-model="row.name" /></template>
        </el-table-column>
        <el-table-column label="丙方证件类型" min-width="120">
          <template #default="{ row }"><el-input v-model="row.idType" /></template>
        </el-table-column>
        <el-table-column label="丙方证件号码" min-width="150">
          <template #default="{ row }"><el-input v-model="row.idNo" /></template>
        </el-table-column>
        <el-table-column label="联系电话" min-width="120">
          <template #default="{ row }"><el-input v-model="row.phone" /></template>
        </el-table-column>
        <el-table-column label="操作" width="70">
          <template #default="{ $index }"><el-button link type="danger" @click="form.partiesC.splice($index, 1)">删除</el-button></template>
        </el-table-column>
      </el-table>
      </section>

      <section class="block">
        <h3>租赁信息</h3>
        <div class="fields">
          <el-form-item class="wide" label="合同编号"><el-input v-model="form.contractNo" /></el-form-item>
          <el-form-item label="签约类型" required><el-input v-model="form.signType" /></el-form-item>
          <el-form-item label="物业选择方式" required>
            <el-radio-group v-model="form.propertyPick">
              <el-radio value="选择绑定">选择绑定</el-radio>
              <el-radio value="手动输入">手动输入</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item class="wide" label="物业名称" required><el-input v-model="form.propertyName" /></el-form-item>
          <el-form-item class="wide" label="承租方通讯地址" required><el-input v-model="form.tenantAddress" /></el-form-item>
          <el-form-item label="出租面积" required>
            <el-input v-model="form.leaseArea"><template #append>㎡</template></el-input>
          </el-form-item>
          <el-form-item label="房屋权属情况" required><el-input v-model="form.ownership" /></el-form-item>
          <el-form-item label="指导价" required>
            <el-input v-model="form.guidePrice"><template #append>元/㎡</template></el-input>
          </el-form-item>
          <el-form-item label="租金类型" required>
            <el-radio-group v-model="form.rentType">
              <el-radio value="正常租金">正常租金</el-radio>
              <el-radio value="其他类租金">其他类租金（按百分比收租等）</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="是否拆分租金单价" required>
            <el-radio-group v-model="form.splitUnitPrice">
              <el-radio value="是">是</el-radio>
              <el-radio value="否">否</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item class="wide" label="租金单价是否递增" required>
            <el-radio-group v-model="form.rentIncrease">
              <el-radio value="是">是</el-radio>
              <el-radio value="否">否</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item class="wide" label="免租期限" required>
            <el-radio-group v-model="form.freePeriod">
              <el-radio v-for="item in freePeriods" :key="item" :value="item">{{ item }}</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="租赁起始日期">
            <el-date-picker v-model="form.leaseStart" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
          </el-form-item>
          <el-form-item label="租赁截止日期" required>
            <el-date-picker v-model="form.leaseEnd" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
          </el-form-item>
          <el-form-item label="押金金额" required>
            <el-input v-model="form.deposit"><template #append>元</template></el-input>
          </el-form-item>
          <el-form-item label="房屋租赁用途" required>
            <el-select v-model="form.purpose" style="width: 100%" filterable allow-create>
              <el-option v-for="item in purposes" :key="item" :label="item" :value="item" />
            </el-select>
          </el-form-item>
          <el-form-item label="水费"><el-input v-model="form.waterFee"><template #append>元/吨</template></el-input></el-form-item>
          <el-form-item label="电费"><el-input v-model="form.electricFee"><template #append>元/度</template></el-input></el-form-item>
          <el-form-item label="燃气费"><el-input v-model="form.gasFee"><template #append>元/m³</template></el-input></el-form-item>
          <el-form-item label="物业管理费"><el-input v-model="form.propertyFee"><template #append>元/㎡/月</template></el-input></el-form-item>
          <el-form-item class="wide" label="其他"><el-input v-model="form.otherFee" placeholder="详见物业管理公司收费明细" /></el-form-item>
          <el-form-item class="wide" label="备注"><el-input v-model="form.remark" type="textarea" :rows="2" /></el-form-item>
        </div>
      </section>
    </el-form>

    <section v-if="mode !== 'audit'" class="block">
      <h3>合同内容</h3>
    <el-table :data="slots" size="small">
      <el-table-column type="index" label="序号" width="60" />
      <el-table-column label="名称" min-width="180">
        <template #default="{ row }">{{ row.name }}</template>
      </el-table-column>
      <el-table-column label="大小" width="90">
        <template #default="{ row }">{{ sizeLabel(fileOf(row.key)?.sizeBytes) }}</template>
      </el-table-column>
      <el-table-column label="上传时间" width="170">
        <template #default="{ row }">{{ formatTime(fileOf(row.key)?.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="160">
        <template #default="{ row }">
          <el-upload v-if="mode === 'edit'" :show-file-list="false" :http-request="(req) => $emit('upload', row.key, req.file)">
            <el-button link type="primary">上传</el-button>
          </el-upload>
          <el-button v-if="fileOf(row.key)" link type="primary" @click="$emit('download', fileOf(row.key))">下载</el-button>
          <el-button v-if="fileOf(row.key) && mode === 'edit'" link @click="$emit('remove-file', fileOf(row.key))">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
    </section>
    <p v-if="extracting" class="hint">正在从合同附件提取表单并生成审核契约…</p>

    <section v-if="mode !== 'edit' && contract" class="block">
      <h3>审核契约</h3>
      <p class="hint">{{ contract.purpose || '供下一步大模型判断是否符合租赁规则' }}。来源 {{ contract.source === 'LLM' ? '大模型' : '规则目录' }}。</p>
      <el-table :data="contract.fields || []" size="small" empty-text="没有待判断的表单字段">
        <el-table-column prop="label" label="字段" width="140" />
        <el-table-column label="取值" min-width="160">
          <template #default="{ row }">{{ cellValue(row.value) }}</template>
        </el-table-column>
        <el-table-column label="判断规则" min-width="240">
          <template #default="{ row }">{{ row.rule || row.point }}</template>
        </el-table-column>
      </el-table>
      <el-table :data="contract.extras || []" size="small" empty-text="没有合同中的其他判断事项" style="margin-top: 8px">
        <el-table-column prop="title" label="事项" width="120" />
        <el-table-column label="判断规则" min-width="220">
          <template #default="{ row }">{{ row.rule || row.requirement }}</template>
        </el-table-column>
        <el-table-column label="合同材料" min-width="220">
          <template #default="{ row }">{{ row.clause || row.quote }}</template>
        </el-table-column>
      </el-table>
      <pre class="json">{{ contractText }}</pre>
    </section>

    <p v-if="mode === 'audit' && !contract" class="hint">还没有审核契约。先在修改页保存表单后会自动生成。</p>
  </div>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  form: { type: Object, required: true },
  files: { type: Array, default: () => [] },
  contract: { type: Object, default: null },
  mode: { type: String, default: 'view' },
  extracting: { type: Boolean, default: false }
})
defineEmits(['upload', 'download', 'remove-file'])

const freePeriods = ['无', '十五日', '一个月', '两个月', '三个月', '四个月', '六个月', '八个月', '其它']
const purposes = ['住宅', '商业', '办公', '工业']
// 槽位标签与入口准入配置保持一致；必传条件由后端按配置校验，前端不自行判断
const slots = [
  { key: 'contract', name: '本次续租合同/合同附件' },
  { key: 'prev_contract', name: '上一次租赁合同' },
  { key: 'appraisal', name: '评估报告/定价依据' },
  { key: 'minutes', name: '会议纪要' },
  { key: 'other', name: '其他' }
]

const contractText = computed(() => {
  if (!props.contract) return ''
  const copy = { ...props.contract }
  delete copy.versionNo
  return JSON.stringify(copy, null, 2)
})
const filesBySlot = computed(() => {
  const map = {}
  for (const file of props.files || []) {
    if (file.slot && !map[file.slot]) map[file.slot] = file
  }
  return map
})

function fileOf(slot) {
  return filesBySlot.value[slot]
}
function addParty(key) {
  const row = key === 'partiesA'
    ? { partyType: '', name: '', creditCode: '', principal: '', phone: '' }
    : key === 'partiesB'
      ? { partyType: '', name: '', idType: '', idNo: '', phone: '' }
      : { name: '', idType: '', idNo: '', phone: '' }
  props.form[key].push(row)
}
function formatTime(v) {
  if (!v) return ''
  return String(v).replace('T', ' ').slice(0, 19)
}
function show(value, unit) {
  if (value == null || String(value).trim() === '') return '—'
  return unit ? `${value} ${unit}` : String(value)
}
function tradeMethodLabel(v) {
  return {
    OPEN_BIDDING: '公开招标', AUCTION: '竞价', COMPETITIVE_NEGOTIATION: '竞争性谈判',
    SINGLE_SOURCE_NEGOTIATION: '单一来源谈判', DIRECT_AGREEMENT: '直接协议', OTHER: '其他法定方式'
  }[v] || v
}
function supportLabel(v) {
  return { COMPLETE: '已提供', MISSING: '未提供' }[v] || v
}
function renewalLabel(v) {
  if (v === true) return '续租'
  if (v === false) return '新签'
  return ''
}
function subjectTypeLabel(v) {
  return { GOVERNMENT_UNIT: '行政事业单位', COLLECTIVE_ENTERPRISE: '集体企业' }[v] || v
}
function propertyScopeLabel(v) {
  return { GOVERNMENT_PROPERTY: '政府物业', COLLECTIVE_PROPERTY: '集体物业' }[v] || v
}
function cellValue(value) {
  if (value == null || value === '') return '—'
  if (Array.isArray(value)) {
    return value.map(item => item?.name || item?.partyType || '').filter(Boolean).join('、') || '—'
  }
  if (typeof value === 'object') return JSON.stringify(value)
  return String(value)
}
function sizeLabel(n) {
  if (n == null) return ''
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  return (n / 1024 / 1024).toFixed(1) + ' MB'
}
</script>

<style scoped>
.sub { margin: 16px 0 8px; font-size: 14px; }
.hint { margin: 8px 12px; color: #86909c; font-size: 12px; }
.required { color: #f53f3f; }
.json { margin: 0; padding: 10px 12px; background: #f7f8fa; border-top: 1px solid #e5e6eb; font-size: 12px; line-height: 1.5; white-space: pre-wrap; }
.block { margin-bottom: 12px; border: 1px solid #e5e6eb; border-radius: 4px; overflow: hidden; background: #fff; }
.block h3 { margin: 0; padding: 8px 12px; background: #f7f8fa; border-bottom: 1px solid #e5e6eb; border-left: 3px solid #1f4e89; font-size: 13px; font-weight: 600; }
.block h3.with-action { display: flex; align-items: center; justify-content: space-between; }
.fields { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; padding: 12px 12px 0; }
.fields .wide { grid-column: 1 / -1; }
.edit-sheet :deep(.el-form-item) { margin-bottom: 12px; }
.edit-sheet :deep(.el-form-item__label) { color: #86909c; font-size: 12px; line-height: 1.4; }
.grid { display: grid; grid-template-columns: 1fr 1fr; }
.grid > div { display: grid; grid-template-columns: 132px 1fr; gap: 8px; padding: 8px 12px; border-bottom: 1px solid #f2f3f5; font-size: 13px; }
.grid > div.wide { grid-column: 1 / -1; }
.grid dt { color: #86909c; }
.grid dd { margin: 0; color: #1d2129; word-break: break-all; }
.block :deep(.el-table) { border-top: none; }
.lease-form :deep(.el-upload) { display: inline-block; margin-right: 8px; }
</style>
