// 规则 DSL 的中文解释：字段/取值词典与字段指南（field-guide.yml）保持一致的展示口径。

export const FIELD_LABEL = {
  lease_area_sqm: '面积', annual_rent: '年租金', monthly_rent: '月租金', appraised_rent: '评估租金',
  deposit_amount: '押金', rent_arrears: '欠租', lease_term_months: '租期（月）',
  extension_months: '延续期限（月）', public_notice_days: '公示天数', bidder_count: '符合条件的意向承租人数量',
  original_base_rent: '原招租底价', price_cut_ratio: '单次降价幅度', cumulative_price_cut: '累计降价幅度',
  days_to_expiry: '距到期天数', lease_method: '是否公开招租', lease_trade_method: '交易方式', nonpublic_reason: '非公开理由',
  nonpublic_support: '非公开证明材料', nonpublic_lawfulness: '非公开合法性',
  single_source_support: '单一来源例外证明', direct_agreement_support: '直接协议例外证明',
  sublease_support: '转租分租例外证明',
  single_source_lawfulness: '单一来源合法性', direct_agreement_lawfulness: '直接协议合法性', entity_type: '单位类型',
  property_use: '物业用途', property_status: '物业状态', property_coowned: '是否共有',
  coowner_consent: '共有人同意', funding_source: '资金来源', rent_adjust_clause: '约定年度调租',
  sublease_clause: '约定不得转租', sublease_occurred: '已发生转租', supervisor_approval_no: '主管部门批复',
  fiscal_filing_no: '财政备案号', investor_approval_no: '出资单位审批', city_approval_no: '政府同意文号',
  platform_type: '交易平台', bid_base_type: '底价依据', appraisal_filing_no: '评估备案号',
  decision_meeting: '研究决策会议', price_below_explanation: '低价书面说明', public_welfare_terms: '公益考核条款',
  annual_filing_no: '年度备案号', special_case_note: '超5年特殊情况说明', internal_decision_no: '内部决策文号',
  internal_decision_done: '内部决策', ownership_proof_type: '权属证明材料', office_affairs_opinion_no: '机关事务部门意见',
  qualification_conditions: '设置承租资格条件', legal_review_no: '法制机构意见',
  nonpublic_tenant_proof: '非公开承租方主体证明', nonpublic_intent_agreement: '非公开意向协议',
  is_renewal: '是否续租', original_lease_area_sqm: '原租赁合同出租面积（㎡）',
  original_lease_term_months: '原租赁合同出租期限（月）', has_rent_free_clause: '本次合同是否约定免租期',
  third_party_assessment_status: '第三方评估报告状态',
  contract_end_date: '合同到期日', contract_type: '合同类型', property_type: '物业类型',
  tenant_type: '承租对象', revenue_mode: '收益方式', change_type: '变更类型', reapproval_no: '变更重新审批号',
  balance_ratio: '担保余额占净资产比例', guarantee_amount: '担保金额', guaranteeee_rating: '被担保方评级',
  counter_guarantee: '是否落实反担保', is_holding_sub: '是否控股子企业', resolution_no: '决议文号',
  disposal_mode: '处置方式', exemption: '豁免情形', book_value: '账面价值', appraised_value: '评估值',
  listing_price: '拟挂牌价', deal_price: '成交价', days_since_assessment: '距评估基准日天数',
  deal_discount: '成交折价率', declaration_material: '申报材料'
}

export const OP_LABEL = {
  eq: '等于', neq: '不等于', gt: '大于', gte: '不低于', lt: '小于', lte: '不超过',
  lt_field: '低于', in: '属于', not_in: '不属于'
}

export const VALUE_LABEL = {
  PUBLIC: '公开招租', NON_PUBLIC: '非公开招租',
  OPEN_BIDDING: '公开招标', AUCTION: '竞价', COMPETITIVE_NEGOTIATION: '竞争性谈判',
  SINGLE_SOURCE_NEGOTIATION: '单一来源谈判', DIRECT_AGREEMENT: '直接协议',
  R1: 'R1 公益/国计民生', R2: 'R2 同层级单位', R3: 'R3 下属单位',
  R4: 'R4 六个月以内', R5: 'R5 涉密/侦查', R6: 'R6 政府同意', UNSPECIFIED: '未说明',
  COMPLETE: '齐全', MISSING: '缺失',
  LAWFUL: '合法', UNLAWFUL: '不合法', UNVERIFIED: '材料待补',
  GENERAL: '普通行政事业单位', INST_PUBLIC: '非参公事业单位', UNHOOKED: '未脱钩经营实体', INST_ENTERPRISE: '事业单位出资企业',
  NORMAL: '正常', SEIZED: '已查封', DANGEROUS: '危险建筑', DISPUTE: '权属纠纷',
  COOWNER_REFUSED: '共有人未同意', OFFICE: '办公用房',
  FISCAL_RENTED: '财政资金租入', FINANCE_LEASE: '融资租入', OWN: '自有', OTHER: '其他',
  COMMERCIAL: '商业', RESIDENTIAL: '住宅',
  SZ_PUBLIC: '深圳市公共资源交易平台', THIRD_PARTY: '第三方平台', NONE: '无',
  GUIDE: '指导价', APPRAISAL: '评估价', LAST_CONTRACT: '上一轮合同',
  CERT: '权属证书', COMMITMENT: '权属承诺函',
  LEASE: '租赁', LEND: '出借', ENTRUST: '委托经营', CONTRACT: '承包经营', JOINT: '联营',
  PUBLIC_HOUSING: '存量公有住房', AFFORDABLE: '政策性保障住房', TALENT_HOUSING: '人才安居',
  INNOVATION_INDUSTRY: '政策性创新型产业用房', FACTORY: '普通厂房',
  STAFF: '本单位职工', QUALIFIED_INDIVIDUAL: '符合条件个人', QUALIFIED_ENTERPRISE: '符合条件企业',
  DONE: '已履行', NOT_DONE: '未履行', UNKNOWN: '未说明',
  PARTY_GROUP: '党组会', OFFICE_MEETING: '办公会',
  FIXED: '固定收益', SHARE: '分成',
  AREA: '面积', PRICE: '价格', TERM: '期限', '': '空'
}

// 字段级取值覆盖：同一个枚举码在不同字段下含义不同（如 OFFICE/NONE/OTHER）。
const FIELD_VALUE_LABEL = {
  property_use: { OFFICE: '办公', COMMERCIAL: '商业', RESIDENTIAL: '住宅', OTHER: '其他' },
  property_status: { OFFICE: '党政机关办公用房', NORMAL: '正常', SEIZED: '已查封', DANGEROUS: '危险建筑', DISPUTE: '权属纠纷', COOWNER_REFUSED: '共有人未同意' },
  platform_type: { SZ_PUBLIC: '深圳市公共资源交易平台', THIRD_PARTY: '第三方平台', NONE: '未通过平台' },
  lease_trade_method: {
    OPEN_BIDDING: '公开招标', AUCTION: '竞价', COMPETITIVE_NEGOTIATION: '竞争性谈判',
    SINGLE_SOURCE_NEGOTIATION: '单一来源谈判', DIRECT_AGREEMENT: '直接协议', OTHER: '其他法定方式'
  },
  third_party_assessment_status: {
    QUALIFIED: '合格', NOT_PROVIDED: '未提供', UNQUALIFIED: '不合格', UNVERIFIABLE: '无法判断'
  }
}

function valueLabel(field, value) {
  const byField = FIELD_VALUE_LABEL[field]
  if (byField && Object.prototype.hasOwnProperty.call(byField, value)) return byField[value]
  if (value === true) return '是'
  if (value === false) return '否'
  if (value === '') return '空'
  return VALUE_LABEL[value] ?? value
}

function explainValue(field, op, value) {
  if (op === 'lt_field') return FIELD_LABEL[value] || value
  if (Array.isArray(value)) return value.map(v => valueLabel(field, v)).join('、')
  return valueLabel(field, value)
}

export function explainCondition(c) {
  if (!c) return ''
  if (c.field === 'declaration_material' && c.op === 'stated') {
    return `材料「${c.value}」应当写明：${c.content}`
  }
  if (c.field === 'declaration_material' && c.op === 'submitted') {
    return `应当提交材料「${c.value}」`
  }
  return `${FIELD_LABEL[c.field] || c.field}${OP_LABEL[c.op] || c.op}${explainValue(c.field, c.op, c.value)}`
}

export function explainDsl(dsl) {
  if (!dsl) return ''
  try {
    const conds = typeof dsl === 'string' ? JSON.parse(dsl) : dsl
    if (!Array.isArray(conds) || !conds.length) return typeof dsl === 'string' ? dsl : ''
    return conds.map(explainCondition).join('，并且')
  } catch {
    return typeof dsl === 'string' ? dsl : ''
  }
}
