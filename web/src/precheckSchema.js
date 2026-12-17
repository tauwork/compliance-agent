// 预审表单快照的字段元数据：标签、分组和选项显示值。
// 字段覆盖 Assistant.vue 三个预审表单的全部 v-model，历史消息据此还原完整表单。

function pct(v) {
  const n = Number(v)
  if (!Number.isFinite(n)) return String(v)
  return `${n}（${Math.round(n * 100)}%）`
}

function ratio(v) {
  const n = Number(v)
  if (!Number.isFinite(n)) return String(v)
  return `${n.toFixed(2)}（${Math.round(n * 100)}%）`
}

export const PRECHECK_SCHEMAS = {
  asset: [
    {
      title: '基本信息',
      fields: [
        { key: 'assetName', label: '资产名称' },
        { key: 'assetCategory', label: '资产类别' },
        { key: 'bookValue', label: '账面价值（万元）' },
        { key: 'appraisedValue', label: '评估值（万元）' },
        { key: 'assessmentDate', label: '评估基准日' },
        { key: 'disposalMode', label: '处置方式' },
        { key: 'exemption', label: '豁免情形', options: { false: '无', true: '符合国家规定非公开协议情形' } },
        { key: 'resolutionNo', label: '决策决议编号' },
        { key: 'listingPrice', label: '拟挂牌价（万元）' },
        { key: 'dealPrice', label: '成交价（万元）' }
      ]
    }
  ],
  guarantee: [
    {
      title: '基本信息',
      fields: [
        { key: 'guaranteeee', label: '被担保方' },
        { key: 'guaranteeType', label: '担保类型' },
        { key: 'guaranteeAmount', label: '本次担保金额（万元）' },
        { key: 'balanceRatio', label: '余额占净资产比例', display: ratio },
        { key: 'guaranteeeeRating', label: '被担保方评级' },
        { key: 'isHoldingSub', label: '本集团控股子企业' },
        { key: 'counterGuarantee', label: '是否落实反担保', options: { false: '未落实', true: '已落实' } },
        { key: 'resolutionNo', label: '决策决议编号' }
      ]
    }
  ],
  lease: [
    {
      title: '基本信息',
      fields: [
        { key: 'assetName', label: '租赁资产名称' },
        { key: 'assetType', label: '资产类型' },
        { key: 'leaseTermMonths', label: '租期（月）' },
        { key: 'monthlyRent', label: '租金（万元/月）' }
      ]
    },
    {
      title: '合规要件（非公开 / 审批 / 价格）',
      fields: [
        { key: 'leaseMethod', label: '是否公开招租', options: { PUBLIC: '公开招租', NON_PUBLIC: '非公开招租' } },
        {
          key: 'leaseTradeMethod', label: '交易方式',
          options: {
            OPEN_BIDDING: '公开招标', AUCTION: '竞价', COMPETITIVE_NEGOTIATION: '竞争性谈判',
            SINGLE_SOURCE_NEGOTIATION: '单一来源谈判', DIRECT_AGREEMENT: '直接协议', OTHER: '其他法定方式'
          }
        },
        { key: 'singleSourceSupport', label: '单一来源例外证明', options: { COMPLETE: '已提供', MISSING: '未提供' } },
        { key: 'directAgreementSupport', label: '直接协议例外证明', options: { COMPLETE: '已提供', MISSING: '未提供' } },
        {
          key: 'nonpublicReason', label: '非公开理由',
          options: {
            R1: 'R1 公益/国计民生', R2: 'R2 同层级单位', R3: 'R3 下属单位',
            R4: 'R4 六个月以内', R5: 'R5 涉密/侦查', R6: 'R6 政府同意', UNSPECIFIED: '未说明'
          }
        },
        { key: 'nonpublicSupport', label: '非公开材料', options: { COMPLETE: '齐全', MISSING: '缺失' } },
        {
          key: 'entityType', label: '单位类型',
          options: { GENERAL: '普通行政事业单位', UNHOOKED: '未脱钩经营实体', INST_ENTERPRISE: '事业单位出资企业' }
        },
        { key: 'appraisedRent', label: '评估租金（万元/月）' },
        { key: 'depositAmount', label: '押金（万元）' },
        { key: 'rentArrears', label: '欠租（万元）' },
        { key: 'extensionMonths', label: '延续执行（月）' },
        { key: 'rentAdjustClause', label: '约定年度调租' },
        { key: 'subleaseClause', label: '约定不得转租' },
        { key: 'subleaseSupport', label: '转租分租例外证明', options: { COMPLETE: '已提供', MISSING: '未提供' } },
        { key: 'supervisorApprovalNo', label: '主管部门批复' },
        { key: 'fiscalFilingNo', label: '财政备案号' },
        { key: 'investorApprovalNo', label: '出资单位审批' },
        { key: 'cityApprovalNo', label: '政府同意文号' },
        { key: 'leaseAreaSqm', label: '面积（㎡）' },
        { key: 'annualRent', label: '年租金（万元）' }
      ]
    },
    {
      title: '申报材料与合同条款（附件读取）',
      fields: [
        {
          key: 'internalDecisionDone', label: '内部决策履行',
          options: { DONE: '已履行', NOT_DONE: '未履行', UNKNOWN: '未说明' }
        },
        {
          key: 'ownershipProofType', label: '权属证明材料',
          options: { CERT: '权属证书', COMMITMENT: '权属承诺函', NONE: '无' }
        },
        { key: 'officeAffairsOpinionNo', label: '机关事务部门意见' },
        { key: 'qualificationConditions', label: '设置承租资格条件' },
        { key: 'legalReviewNo', label: '法制机构意见' },
        { key: 'propertyCoowned', label: '物业是否共有产权' },
        { key: 'nonpublicTenantProof', label: '非公开承租方主体证明', options: { false: '未提供', true: '已提供' } },
        { key: 'nonpublicIntentAgreement', label: '非公开意向协议', options: { false: '未提供', true: '已提供' } }
      ]
    },
    {
      title: '高级要件（按法条）',
      fields: [
        {
          key: 'propertyStatus', label: '物业状态',
          options: {
            NORMAL: '正常', SEIZED: '已查封', DANGEROUS: '危险建筑', DISPUTE: '权属纠纷',
            COOWNER_REFUSED: '共有人未同意', OFFICE: '党政机关办公用房'
          }
        },
        {
          key: 'fundingSource', label: '资金来源',
          options: { FISCAL_RENTED: '财政资金租入', FINANCE_LEASE: '融资租入', OWN: '自有', OTHER: '其他' }
        },
        { key: 'coownerConsent', label: '共有人同意' },
        {
          key: 'propertyUse', label: '物业用途',
          options: { OFFICE: '办公', COMMERCIAL: '商业', RESIDENTIAL: '住宅', OTHER: '其他' }
        },
        {
          key: 'platformType', label: '交易平台',
          options: { SZ_PUBLIC: '深圳市公共资源交易平台', THIRD_PARTY: '第三方平台', NONE: '未通过平台' }
        },
        {
          key: 'bidBaseType', label: '底价依据',
          options: { GUIDE: '指导价', APPRAISAL: '评估底价', LAST_CONTRACT: '上一轮合同' }
        },
        { key: 'appraisalFilingNo', label: '评估报告备案号' },
        { key: 'bidderCount', label: '符合条件的意向承租人数量' },
        { key: 'publicNoticeDays', label: '公示天数' },
        { key: 'originalBaseRent', label: '原招租底价（万元/月）' },
        { key: 'priceCutRatio', label: '单次降价幅度', display: pct },
        { key: 'cumulativePriceCut', label: '累计降价幅度', display: pct },
        { key: 'priceBelowExplanation', label: '低价书面说明', options: { false: '无', true: '有' } },
        { key: 'decisionMeeting', label: '研究决策会议', options: { PARTY_GROUP: '党组会', OFFICE_MEETING: '办公会' } },
        { key: 'subleaseOccurred', label: '实际转租' },
        { key: 'publicWelfareTerms', label: '公益考核条款', options: { false: '无', true: '有' } },
        { key: 'annualFilingNo', label: '年度备案号' },
        { key: 'contractEndDate', label: '合同到期日' },
        { key: 'specialCaseNote', label: '超5年特殊情况说明', options: { false: '无', true: '有' } },
        { key: 'internalDecisionNo', label: '内部决策文号' },
        {
          key: 'contractType', label: '合同类型',
          options: { LEASE: '租赁', LEND: '出借', ENTRUST: '委托经营', CONTRACT: '承包经营', JOINT: '联营' }
        },
        { key: 'bearsOperatingRisk', label: '承担经营风险' },
        { key: 'revenueMode', label: '收益方式', options: { FIXED: '固定收益', SHARE: '分成' } },
        {
          key: 'propertyType', label: '物业类型',
          options: {
            COMMERCIAL: '商业', PUBLIC_HOUSING: '存量公有住房', AFFORDABLE: '政策性保障住房',
            TALENT_HOUSING: '人才安居', INNOVATION_INDUSTRY: '政策性创新型产业用房',
            FACTORY: '普通厂房', OTHER: '其他'
          }
        },
        {
          key: 'tenantType', label: '承租人类型',
          options: {
            STAFF: '本单位职工', QUALIFIED_INDIVIDUAL: '符合条件个人',
            QUALIFIED_ENTERPRISE: '符合条件企业', OTHER: '其他'
          }
        },
        { key: 'isSupportingCommercial', label: '配建商业/配套' },
        { key: 'approvalDate', label: '批复日期' },
        { key: 'contractSignedDate', label: '合同签订日期' },
        { key: 'uploadDate', label: '合同上传日期' }
      ]
    }
  ]
}

export function isEmptyValue(value) {
  return value === null || value === undefined || value === ''
}

export function displayFieldValue(field, value) {
  if (isEmptyValue(value)) return '未填'
  if (field && typeof field.display === 'function') return field.display(value)
  if (field && field.options) {
    const hit = field.options[String(value)]
    if (hit !== undefined) return hit
  }
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (typeof value === 'object') {
    try { return JSON.stringify(value) } catch { return String(value) }
  }
  return String(value)
}

export function schemaFor(scenario) {
  return PRECHECK_SCHEMAS[scenario] || []
}
