package com.pcmvp.audit.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.audit.domain.LeaseDeclaration;
import com.pcmvp.audit.domain.PrecheckOpinion;
import com.pcmvp.audit.mapper.LeaseDeclarationMapper;
import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.AuditVerdict;
import com.pcmvp.audit.review.DecisionViewAssembler;
import com.pcmvp.audit.review.NonpublicLawfulness;
import com.pcmvp.audit.review.PredicateDerivedEvaluator;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.model.SegmentException;
import com.pcmvp.rule.service.EntryGateService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 场景C前置预审（资源条线·资产租赁）：
 * 归一化事实（定价方式/租期/租金对照/续签/决议）→ 规则同步评估（L1-L4）→ 意见单 → 风险事件 → 哈希链留痕。
 */
@Service
public class LeasePrecheckService {

    private static final Logger log = LoggerFactory.getLogger(LeasePrecheckService.class);

    private final LeaseDeclarationMapper declMapper;
    private final AuditEngine engine;
    private final PrecheckSupport support;
    private final MaterialRowWriter materialRows;
    private final DecisionViewAssembler decisionView;
    private final PredicateDerivedEvaluator predicateDerived;
    private final EntryGateService entryGate;

    public LeasePrecheckService(LeaseDeclarationMapper declMapper,
                                AuditEngine engine, PrecheckSupport support,
                                MaterialRowWriter materialRows, DecisionViewAssembler decisionView,
                                PredicateDerivedEvaluator predicateDerived, EntryGateService entryGate) {
        this.declMapper = declMapper;
        this.engine = engine;
        this.support = support;
        this.materialRows = materialRows;
        this.decisionView = decisionView;
        this.predicateDerived = predicateDerived;
        this.entryGate = entryGate;
    }

    @Transactional
    public Map<String, Object> submit(LeaseDeclaration d) {
        long start = System.currentTimeMillis();
        if (d.getAssetName() == null || d.getAssetName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "租赁资产名称不能为空");
        }
        // 条线必填：不选条线就不允许预审，避免政府申报跑集体规则
        LeaseSegment segment = LeaseSegment.parse(d.getLeaseSegment());
        if (segment == null) {
            throw SegmentException.required("资产租赁申报必须选择业务条线（政府物业 / 集体物业）");
        }
        d.setLeaseSegment(segment.name());
        Map<String, Object> fact = normalize(d);
        checkEntryGate(d, fact);
        d.setId(null);
        d.setDeclNo("LEASE-" + System.currentTimeMillis());
        if (d.getSubmitter() == null || d.getSubmitter().isBlank()) d.setSubmitter("申报人A");
        d.setStatus("submitted");
        d.setCreatedAt(LocalDateTime.now());
        declMapper.insert(d);
        materialRows.save(d.getId(), "lease", d.getMaterialRows(), "lease", d.getLeaseSegment());

        fact.put("lease_segment", d.getLeaseSegment());
        fact.putAll(MaterialRowWriter.materialFacts(d.getMaterialRows()));
        AuditVerdict verdict = engine.judgeForm("lease", fact, d.getLeaseSegment());
        List<RuleHit> hits = verdict.hits();
        PrecheckOpinion opinion = support.buildOpinion(d.getId(), "lease", verdict, d.getLeaseSegment());
        support.appendChain(d.getDeclNo(), d, opinion, hits);
        support.createRiskEvents(d.getDeclNo(), "资产租赁：" + d.getAssetName(), fact, hits, d.getLeaseSegment());

        log.info("precheck submit scenario=lease segment={} declNo={} result={} hits={} cost={}ms",
                d.getLeaseSegment(), d.getDeclNo(), opinion.getResult(), hits.size(),
                System.currentTimeMillis() - start);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("declaration", d);
        out.put("opinion", opinion);
        out.put("hits", hits);
        out.put("decisionView", decisionView.assemble(fact, verdict, hits, d.getLeaseSegment()));
        return out;
    }

    Map<String, Object> normalize(LeaseDeclaration d) {
        Map<String, Object> f = new HashMap<>();
        f.put("lease_method", d.getLeaseMethod() == null ? "" : d.getLeaseMethod());
        f.put("lease_trade_method", nz(d.getLeaseTradeMethod()));
        f.put("single_source_support", nz(d.getSingleSourceSupport()));
        f.put("direct_agreement_support", nz(d.getDirectAgreementSupport()));
        f.put("nonpublic_reason", d.getNonpublicReason() == null ? "" : d.getNonpublicReason());
        f.put("nonpublic_support", d.getNonpublicSupport() == null ? "" : d.getNonpublicSupport());
        f.put("entity_type", d.getEntityType() == null ? "" : d.getEntityType());
        f.put("subject_type", nz(d.getSubjectType()));
        f.put("jurisdiction", nz(d.getJurisdiction()));
        f.put("property_scope", nz(d.getPropertyScope()));
        f.put("lease_term_months", d.getLeaseTermMonths() == null ? null : d.getLeaseTermMonths().doubleValue());
        f.put("extension_months", d.getExtensionMonths() == null ? null : d.getExtensionMonths().doubleValue());
        f.put("monthly_rent", d.getMonthlyRent() == null ? null : d.getMonthlyRent().doubleValue());
        f.put("appraised_rent", d.getAppraisedRent() == null ? null : d.getAppraisedRent().doubleValue());
        f.put("deposit_amount", d.getDepositAmount() == null ? null : d.getDepositAmount().doubleValue());
        f.put("rent_arrears", d.getRentArrears() == null ? null : d.getRentArrears().doubleValue());
        f.put("rent_adjust_clause", Boolean.TRUE.equals(d.getRentAdjustClause()));
        f.put("sublease_clause", Boolean.TRUE.equals(d.getSubleaseClause()));
        f.put("sublease_support", nz(d.getSubleaseSupport()));
        f.put("supervisor_approval_no", nz(d.getSupervisorApprovalNo()));
        f.put("fiscal_filing_no", nz(d.getFiscalFilingNo()));
        f.put("investor_approval_no", nz(d.getInvestorApprovalNo()));
        f.put("city_approval_no", nz(d.getCityApprovalNo()));
        f.put("lease_area_sqm", d.getLeaseAreaSqm() == null ? null : d.getLeaseAreaSqm().doubleValue());
        f.put("annual_rent", d.getAnnualRent() == null ? null : d.getAnnualRent().doubleValue());
        f.put("property_status", nz(d.getPropertyStatus()));
        f.put("funding_source", nz(d.getFundingSource()));
        f.put("coowner_consent", d.getCoownerConsent());
        f.put("property_use", nz(d.getPropertyUse()));
        f.put("platform_type", nz(d.getPlatformType()));
        f.put("trade_record_no", nz(d.getTradeRecordNo()));
        f.put("bid_base_type", nz(d.getBidBaseType()));
        f.put("appraisal_filing_no", nz(d.getAppraisalFilingNo()));
        f.put("plan_filing_no", nz(d.getPlanFilingNo()));
        f.put("bidder_count", d.getBidderCount() == null ? null : d.getBidderCount().doubleValue());
        f.put("public_notice_days", d.getPublicNoticeDays() == null ? null : d.getPublicNoticeDays().doubleValue());
        f.put("original_base_rent", d.getOriginalBaseRent() == null ? null : d.getOriginalBaseRent().doubleValue());
        f.put("price_cut_ratio", d.getPriceCutRatio() == null ? null : d.getPriceCutRatio().doubleValue());
        f.put("cumulative_price_cut", d.getCumulativePriceCut() == null ? null : d.getCumulativePriceCut().doubleValue());
        f.put("price_below_explanation", d.getPriceBelowExplanation());
        f.put("decision_meeting", nz(d.getDecisionMeeting()));
        f.put("sublease_occurred", d.getSubleaseOccurred());
        f.put("public_welfare_terms", d.getPublicWelfareTerms());
        f.put("annual_filing_no", nz(d.getAnnualFilingNo()));
        f.put("change_type", nz(d.getChangeType()));
        f.put("reapproval_no", nz(d.getReapprovalNo()));
        f.put("contract_end_date", d.getContractEndDate() == null ? null : d.getContractEndDate().toString());
        Integer days = d.getDaysToExpiry();
        if (days == null && d.getContractEndDate() != null) {
            days = (int) java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(), d.getContractEndDate());
        }
        f.put("days_to_expiry", days == null ? null : days.doubleValue());
        f.put("internal_decision_no", nz(d.getInternalDecisionNo()));
        f.put("special_case_note", d.getSpecialCaseNote());
        f.put("force_majeure_clause", d.getForceMajeureClause());
        f.put("contract_type", nz(d.getContractType()));
        f.put("bears_operating_risk", d.getBearsOperatingRisk());
        f.put("revenue_mode", nz(d.getRevenueMode()));
        f.put("property_type", nz(d.getPropertyType()));
        f.put("tenant_type", nz(d.getTenantType()));
        f.put("is_supporting_commercial", d.getIsSupportingCommercial());
        f.put("policy_program", nz(d.getPolicyProgram()));
        f.put("approval_date", d.getApprovalDate() == null ? null : d.getApprovalDate().toString());
        f.put("contract_signed_date", d.getContractSignedDate() == null ? null : d.getContractSignedDate().toString());
        f.put("upload_date", d.getUploadDate() == null ? null : d.getUploadDate().toString());
        f.put("welfare_assessment_result", nz(d.getWelfareAssessmentResult()));
        f.put("internal_decision_done", nz(d.getInternalDecisionDone()));
        f.put("ownership_proof_type", nz(d.getOwnershipProofType()));
        f.put("office_affairs_opinion_no", nz(d.getOfficeAffairsOpinionNo()));
        f.put("qualification_conditions", d.getQualificationConditions());
        f.put("legal_review_no", nz(d.getLegalReviewNo()));
        f.put("property_coowned", d.getPropertyCoowned());
        f.put("nonpublic_tenant_proof", d.getNonpublicTenantProof());
        f.put("nonpublic_intent_agreement", d.getNonpublicIntentAgreement());
        f.put("is_renewal", Boolean.TRUE.equals(d.getIsRenewal()));
        f.put("original_lease_area_sqm",
                d.getOriginalLeaseAreaSqm() == null ? null : d.getOriginalLeaseAreaSqm().doubleValue());
        f.put("original_lease_term_months",
                d.getOriginalLeaseTermMonths() == null ? null : d.getOriginalLeaseTermMonths().doubleValue());
        // 保留 null，不得转成 false：抽取缺失要按黄灯待人工核查呈现
        f.put("has_rent_free_clause", d.getHasRentFreeClause());
        f.put("third_party_assessment_status", blankToNull(d.getThirdPartyAssessmentStatus()));
        f.put("nonpublic_lawfulness", NonpublicLawfulness.evaluate(
                d.getLeaseMethod(), d.getNonpublicReason(), d.getLeaseTermMonths(),
                d.getNonpublicSupport(), d.getCityApprovalNo()));
        if (predicateDerived != null) {
            predicateDerived.evaluate(f);
        }
        return f;
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    private static String blankToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** 入口准入：按域配置校验必传附件槽位；不通过不得落申报单、不生成预审意见。 */
    private void checkEntryGate(LeaseDeclaration d, Map<String, Object> fact) {
        entryGate.requireKnownSlots("lease", d.getAttachmentSlots());
        Set<String> slots = new LinkedHashSet<>();
        if (d.getAttachmentSlots() != null) {
            for (String slot : d.getAttachmentSlots()) {
                if (slot != null && !slot.isBlank()) slots.add(slot.trim());
            }
        }
        List<String> violations = entryGate.check("lease", fact, slots);
        if (!violations.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, String.join("；", violations));
        }
    }

    public PrecheckOpinion opinionOf(Long declarationId) {
        PrecheckOpinion op = support.opinionLatest(declarationId, "lease");
        if (op == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "预审意见单不存在");
        return op;
    }

    public List<LeaseDeclaration> declarations() {
        return declMapper.selectList(new LambdaQueryWrapper<LeaseDeclaration>()
                .orderByDesc(LeaseDeclaration::getId));
    }

    public LeaseDeclaration declaration(Long id) {
        LeaseDeclaration d = declMapper.selectById(id);
        if (d == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "租赁申报单不存在");
        return d;
    }
}
