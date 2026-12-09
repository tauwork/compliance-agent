export const FIELDS = {
  asset: [
    ['assetName', '资产名称'], ['assetCategory', '资产类别'], ['bookValue', '账面价值（万元）'],
    ['appraisedValue', '评估值（万元）'], ['assessmentDate', '评估基准日'], ['disposalMode', '处置方式'],
    ['exemption', '豁免情形'], ['resolutionNo', '决策决议编号'], ['listingPrice', '拟挂牌价（万元）'],
    ['dealPrice', '成交价（万元）']
  ],
  guarantee: [
    ['guaranteeee', '被担保方'], ['guaranteeType', '担保类型'], ['guaranteeAmount', '本次担保金额（万元）'],
    ['balanceRatio', '担保余额占净资产比例'], ['guaranteeeeRating', '被担保方评级'],
    ['isHoldingSub', '是否本集团控股子企业'], ['counterGuarantee', '是否落实反担保'], ['resolutionNo', '决策决议编号']
  ],
  lease: [
    ['assetName', '租赁资产名称'], ['assetType', '资产类型'],
    ['leaseTermMonths', '租期（月）'], ['monthlyRent', '租金（万元/月）'],
    ['leaseMethod', '招租方式'], ['nonpublicReason', '非公开理由'], ['nonpublicSupport', '非公开材料'],
    ['entityType', '单位类型'], ['appraisedRent', '评估租金（万元/月）'], ['depositAmount', '押金（万元）'],
    ['rentArrears', '欠租（万元）'], ['extensionMonths', '延续执行（月）'], ['rentAdjustClause', '约定年度调租'],
    ['subleaseClause', '约定不得转租'], ['supervisorApprovalNo', '主管部门批复'], ['fiscalFilingNo', '财政备案号'],
    ['investorApprovalNo', '出资单位审批'], ['cityApprovalNo', '政府同意文号'],
    ['leaseAreaSqm', '面积（㎡）'], ['annualRent', '年租金（万元）'],
    ['internalDecisionDone', '内部决策履行'], ['ownershipProofType', '权属证明材料'],
    ['officeAffairsOpinionNo', '机关事务部门意见'], ['qualificationConditions', '是否设置承租资格条件'],
    ['legalReviewNo', '法制机构意见'],
    ['materialPlanSubmitted', '是否提交出租方案'], ['materialPlanLocation', '出租方案-地理位置'],
    ['materialPlanOwnership', '出租方案-产权情况'], ['materialPlanStatus', '出租方案-实物现状'],
    ['materialPlanReason', '出租方案-出租理由'], ['materialPlanMethod', '出租方案-招租方式'],
    ['materialPlanArea', '出租方案-出租面积'], ['materialPlanTerm', '出租方案-出租期限'],
    ['materialPlanPrice', '出租方案-月租金评估价或底价'], ['materialPlanOperation', '出租方案-是否委托运营'],
    ['materialFormSubmitted', '是否提交申报审批表'], ['propertyCoowned', '物业是否共有产权'],
    ['nonpublicTenantProof', '非公开承租方主体证明'], ['nonpublicIntentAgreement', '非公开意向协议']
  ]
}

const SCENARIO_NAME = { asset: '资产处置', guarantee: '对外担保', lease: '资产租赁' }

export function scenarioName(code) {
  return SCENARIO_NAME[code] || code
}

function todayStr() {
  const d = new Date()
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

function hitWhy(list) {
  return list.map(h => `${h.code} ${h.name}`).join('；')
}

export function reviseForm(scenario, form, hitList) {
  const next = JSON.parse(JSON.stringify(form || {}))
  const reasons = {}
  const mark = (key, value, why) => {
    if (typeof value === 'number' && typeof next[key] === 'number' && Math.abs(next[key] - value) < 1e-9) return
    if (next[key] === value) return
    next[key] = value
    reasons[key] = why
  }
  const picked = (pred) => (hitList || []).filter(pred)
  if (scenario === 'asset') {
    const enter = picked(h => h.code === 'R1' || (h.name || '').includes('进场'))
    const reassess = picked(h => h.code === 'R2' || ((h.name || '').includes('评估') && (h.name || '').includes('有效期')))
    const listing = picked(h => h.code === 'R3' || (h.name || '').includes('挂牌价'))
    const resolution = picked(h => h.code === 'R4' || (h.name || '').includes('决议') || (h.name || '').includes('决策'))
    const deal = picked(h => h.code === 'R5' || (h.name || '').includes('成交'))
    if (enter.length) mark('disposalMode', '进场挂牌转让', hitWhy(enter))
    if (reassess.length) mark('assessmentDate', todayStr(), hitWhy(reassess))
    if (listing.length) mark('listingPrice', Number(next.appraisedValue || 0), hitWhy(listing))
    if (resolution.length && !String(next.resolutionNo || '').trim()) mark('resolutionNo', '待补-党委会/董事会决议', hitWhy(resolution))
    if (deal.length) mark('dealPrice', Math.round(Number(next.listingPrice || 0) * 0.9 * 100) / 100, hitWhy(deal))
  } else if (scenario === 'guarantee') {
    const ratio = picked(h => h.code === 'G1' || (h.name || '').includes('余额'))
    const rating = picked(h => h.code === 'G2' || (h.name || '').includes('资质') || (h.name || '').includes('评级'))
    const resolution = picked(h => h.code === 'G3' || (h.name || '').includes('决议') || (h.name || '').includes('决策'))
    const counter = picked(h => h.code === 'G4' || (h.name || '').includes('反担保'))
    if (ratio.length) mark('balanceRatio', 0.5, hitWhy(ratio))
    if (rating.length) mark('guaranteeeeRating', 'BBB', hitWhy(rating))
    if (counter.length) mark('counterGuarantee', true, hitWhy(counter))
    if (resolution.length && !String(next.resolutionNo || '').trim()) mark('resolutionNo', '待补-党委会/董事会决议', hitWhy(resolution))
  } else if (scenario === 'lease') {
    const auction = picked(h => h.code === 'L1' || (h.name || '').includes('竞价'))
    const term = picked(h => h.code === 'L2' || (h.name || '').includes('租期'))
    const rent = picked(h => h.code === 'L3' || (h.name || '').includes('租金'))
    if (auction.length) mark('leaseMethod', 'PUBLIC', hitWhy(auction))
    if (term.length) mark('leaseTermMonths', 60, hitWhy(term))
    if (rent.length) mark('monthlyRent', Number(next.appraisedRent || 0), hitWhy(rent))

    const nonpublic = picked(h => (h.name || '').includes('非公开') && (h.name || '').includes('法定情形'))
    const support = picked(h => (h.name || '').includes('理由材料'))
    const overTen = picked(h => (h.name || '').includes('超过10年'))
    const extension = picked(h => (h.name || '').includes('延续执行'))
    const approval = picked(h => (h.name || '').includes('未经审批') || (h.name || '').includes('未备案'))

    if (nonpublic.length) {
      if (!next.nonpublicReason || next.nonpublicReason === 'UNSPECIFIED') {
        mark('nonpublicReason', 'R1', '需按实际情况选择 R1–R6；示例先按 R1 处理：' + hitWhy(nonpublic))
      }
      mark('nonpublicSupport', 'COMPLETE', '补充非公开理由证明材料：' + hitWhy(nonpublic))
    }
    if (support.length) mark('nonpublicSupport', 'COMPLETE', hitWhy(support))
    if (overTen.length) {
      mark('leaseTermMonths', 120, hitWhy(overTen))
      if (!String(next.cityApprovalNo || '').trim()) {
        mark('cityApprovalNo', '待补-市政府批准文件', hitWhy(overTen))
      }
    }
    if (extension.length) mark('extensionMonths', 3, hitWhy(extension))
    if (approval.length) {
      if (!String(next.supervisorApprovalNo || '').trim()) mark('supervisorApprovalNo', '待补-主管部门批复', hitWhy(approval))
      if (!String(next.fiscalFilingNo || '').trim()) mark('fiscalFilingNo', '待补-财政备案', hitWhy(approval))
    }
  }
  return { next, reasons }
}

export function showValue(key, value) {
  if (value === null || value === undefined || value === '') return '未填'
  if (key === 'exemption') return value ? '符合国家规定非公开协议情形' : '无'
  if (key === 'isHoldingSub') return value ? '是' : '否'
  if (key === 'rentAdjustClause' || key === 'subleaseClause' || key === 'qualificationConditions'
    || key === 'materialPlanSubmitted' || key === 'materialFormSubmitted' || key === 'propertyCoowned'
    || key === 'nonpublicTenantProof' || key === 'nonpublicIntentAgreement'
    || key === 'materialPlanLocation' || key === 'materialPlanOwnership' || key === 'materialPlanStatus'
    || key === 'materialPlanReason' || key === 'materialPlanMethod' || key === 'materialPlanArea'
    || key === 'materialPlanTerm' || key === 'materialPlanPrice' || key === 'materialPlanOperation') return value ? '是' : '否'
  if (key === 'leaseMethod') return { PUBLIC: '公开招租', NON_PUBLIC: '非公开招租' }[value] || value
  if (key === 'nonpublicReason') return {
    R1: 'R1 公益/国计民生', R2: 'R2 同层级单位', R3: 'R3 下属单位',
    R4: 'R4 六个月以内', R5: 'R5 涉密/侦查', R6: 'R6 政府同意', UNSPECIFIED: '未说明'
  }[value] || value
  if (key === 'nonpublicSupport') return { COMPLETE: '齐全', MISSING: '缺失' }[value] || value
  if (key === 'entityType') return {
    GENERAL: '普通行政事业单位', UNHOOKED: '未脱钩经营实体', INST_ENTERPRISE: '事业单位出资企业'
  }[value] || value
  if (key === 'counterGuarantee') return value ? '已落实' : '未落实'
  if (key === 'internalDecisionDone') return { DONE: '已履行', NOT_DONE: '未履行', UNKNOWN: '未说明' }[value] || value
  if (key === 'ownershipProofType') return { CERT: '权属证书', COMMITMENT: '权属承诺函', NONE: '无' }[value] || value
  if (key === 'balanceRatio') return `${Number(value).toFixed(2)}（${Math.round(Number(value) * 100)}%）`
  if (typeof value === 'number') return String(value)
  return String(value)
}

export function revisionRows(scenario, form, hitList) {
  const { next, reasons } = reviseForm(scenario, form, hitList)
  return (FIELDS[scenario] || []).map(([key, label]) => ({
    key, label,
    before: showValue(key, form?.[key]),
    after: showValue(key, next[key]),
    changed: !!reasons[key],
    why: reasons[key] || ''
  }))
}
