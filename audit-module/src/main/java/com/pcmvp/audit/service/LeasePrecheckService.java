package com.pcmvp.audit.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.domain.LeaseDeclaration;
import com.pcmvp.audit.domain.PrecheckOpinion;
import com.pcmvp.audit.mapper.LeaseDeclarationMapper;
import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.AuditVerdict;
import com.pcmvp.audit.review.ContentCheckService;
import com.pcmvp.audit.review.NonpublicLawfulness;
import com.pcmvp.rule.model.RuleHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 场景C前置预审（资源条线·资产租赁）：
 * 归一化事实（定价方式/租期/租金对照/续签/决议）→ 规则同步评估（L1-L4）→ 意见单 → 风险事件 → 哈希链留痕。
 */
@Service
public class LeasePrecheckService {

    private static final Logger log = LoggerFactory.getLogger(LeasePrecheckService.class);
    private static final ObjectMapper OM = new ObjectMapper();

    private final LeaseDeclarationMapper declMapper;
    private final AuditEngine engine;
    private final PrecheckSupport support;

    public LeasePrecheckService(LeaseDeclarationMapper declMapper,
                                AuditEngine engine, PrecheckSupport support) {
        this.declMapper = declMapper;
        this.engine = engine;
        this.support = support;
    }

    @Transactional
    public Map<String, Object> submit(LeaseDeclaration d) {
        long start = System.currentTimeMillis();
        if (d.getAssetName() == null || d.getAssetName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "租赁资产名称不能为空");
        }
        d.setId(null);
        d.setDeclNo("LEASE-" + System.currentTimeMillis());
        if (d.getSubmitter() == null || d.getSubmitter().isBlank()) d.setSubmitter("申报人A");
        d.setStatus("submitted");
        d.setCreatedAt(LocalDateTime.now());
        declMapper.insert(d);

        Map<String, Object> fact = normalize(d);
        AuditVerdict verdict = engine.judgeForm("lease", fact, attachmentTexts(d.getAttachmentTextsJson()));
        List<RuleHit> hits = verdict.hits();
        PrecheckOpinion opinion = support.buildOpinion(d.getId(), "lease", verdict);
        support.appendChain(d.getDeclNo(), d, opinion, hits);
        support.createRiskEvents(d.getDeclNo(), "资产租赁：" + d.getAssetName(), fact, hits);

        log.info("precheck submit scenario=lease declNo={} result={} hits={} cost={}ms",
                d.getDeclNo(), opinion.getResult(), hits.size(), System.currentTimeMillis() - start);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("declaration", d);
        out.put("opinion", opinion);
        out.put("hits", hits);
        return out;
    }

    Map<String, Object> normalize(LeaseDeclaration d) {
        Map<String, Object> f = new HashMap<>();
        f.put("lease_method", d.getLeaseMethod() == null ? "" : d.getLeaseMethod());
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
        f.put("material_plan_submitted", d.getMaterialPlanSubmitted());
        f.put("material_plan_location", d.getMaterialPlanLocation());
        f.put("material_plan_ownership", d.getMaterialPlanOwnership());
        f.put("material_plan_status", d.getMaterialPlanStatus());
        f.put("material_plan_reason", d.getMaterialPlanReason());
        f.put("material_plan_method", d.getMaterialPlanMethod());
        f.put("material_plan_area", d.getMaterialPlanArea());
        f.put("material_plan_term", d.getMaterialPlanTerm());
        f.put("material_plan_price", d.getMaterialPlanPrice());
        f.put("material_plan_operation", d.getMaterialPlanOperation());
        f.put("material_form_submitted", d.getMaterialFormSubmitted());
        f.put("property_coowned", d.getPropertyCoowned());
        f.put("nonpublic_tenant_proof", d.getNonpublicTenantProof());
        f.put("nonpublic_intent_agreement", d.getNonpublicIntentAgreement());
        applyContractTerms(f, d.getContractTermsJson());
        applyMaterialChecklist(f, d.getMaterialChecklistJson());
        applyPlanItems(f, d.getMaterialPlanJson());
        f.put("nonpublic_lawfulness", NonpublicLawfulness.evaluate(
                d.getLeaseMethod(), d.getNonpublicReason(), d.getLeaseTermMonths(),
                d.getNonpublicSupport(), d.getCityApprovalNo()));
        return f;
    }

    /** 表单带来的附件文本：[{"name":"文件名","text":"可读文本"}]。格式不对时按没有附件处理，不影响预审。 */
    static List<ContentCheckService.SourceDocument> attachmentTexts(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = OM.readTree(json);
            if (root == null || !root.isArray()) {
                return List.of();
            }
            List<ContentCheckService.SourceDocument> out = new ArrayList<>();
            for (JsonNode node : root) {
                String name = node.path("name").asText("");
                String text = node.path("text").asText("");
                if (!text.isBlank()) {
                    out.add(new ContentCheckService.SourceDocument(name, text));
                }
            }
            return out;
        } catch (Exception e) {
            log.warn("attachment texts unparsable, treated as no attachment");
            return List.of();
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * 合同条款 JSON → 逐项事实。FOUND=true、MISSING=false、UNKNOWN=不写字段（null 不命中任何规则）。
     * 只有 13 项全部 FOUND 才算齐全；任一项 UNKNOWN 时 complete 不下结论。
     */
    private static void applyContractTerms(Map<String, Object> f, String json) {
        if (json == null || json.isBlank()) return;
        try {
            var root = OM.readTree(json);
            if (root == null || !root.isObject()) return;
            boolean anyMissing = false;
            boolean anyUnknown = false;
            List<String> missing = new java.util.ArrayList<>();
            var it = root.fields();
            while (it.hasNext()) {
                var e = it.next();
                String key = e.getKey();
                String status = e.getValue() == null ? "" : e.getValue().asText("").trim().toUpperCase();
                if (status.equals("FOUND")) {
                    f.put("contract_term_" + key, true);
                } else if (status.equals("MISSING")) {
                    f.put("contract_term_" + key, false);
                    anyMissing = true;
                    missing.add(key);
                } else {
                    anyUnknown = true;
                }
            }
            if (anyMissing) {
                f.put("contract_terms_complete", false);
                f.put("contract_terms_missing", String.join(",", missing));
            } else if (!anyUnknown) {
                f.put("contract_terms_complete", true);
            }
        } catch (Exception ignored) {
            // 抽取结果损坏时按“没有结论”处理，不因 JSON 影响预审
        }
    }

    private static void applyMaterialChecklist(Map<String, Object> f, String json) {
        if (json == null || json.isBlank()) return;
        try {
            var root = OM.readTree(json);
            if (root == null || !root.isObject()) return;
            var office = root.path("material_office_affairs");
            var ownership = root.path("material_ownership");
            if ("MISSING".equalsIgnoreCase(office.asText("")) && !f.containsKey("office_affairs_opinion_no")) {
                f.put("office_affairs_opinion_no", "");
            }
            if ("MISSING".equalsIgnoreCase(ownership.asText("")) && !f.containsKey("ownership_proof_type")) {
                f.put("ownership_proof_type", "NONE");
            }
            // 只有材料清单明确“未提交”才写成 false；UNKNOWN/未检出永远不写。
            if ("NOT_SUBMITTED".equalsIgnoreCase(root.path("material_plan").asText(""))
                    && f.get("material_plan_submitted") == null) {
                f.put("material_plan_submitted", false);
            }
            if ("NOT_SUBMITTED".equalsIgnoreCase(root.path("material_form").asText(""))
                    && f.get("material_form_submitted") == null) {
                f.put("material_form_submitted", false);
            }
        } catch (Exception ignored) {
            // 同上
        }
    }

    /**
     * 出租方案 9 项内容三态：FOUND=true、MISSING=false、UNKNOWN 不写。
     * 表单已显式给出布尔值时以表单为准，避免旧 JSON 覆盖人工核对结果。
     */
    private static void applyPlanItems(Map<String, Object> f, String json) {
        if (json == null || json.isBlank()) return;
        try {
            var root = OM.readTree(json);
            if (root == null || !root.isObject()) return;
            var it = root.fields();
            while (it.hasNext()) {
                var e = it.next();
                String raw = e.getKey();
                String shortKey = raw.startsWith("material_plan_")
                        ? raw.substring("material_plan_".length()) : raw;
                String key = "material_plan_" + shortKey;
                if (f.get(key) != null) continue;
                String status = e.getValue() == null ? "" : e.getValue().asText("").trim().toUpperCase();
                if ("FOUND".equals(status)) {
                    f.put(key, true);
                } else if ("MISSING".equals(status)) {
                    f.put(key, false);
                }
            }
        } catch (Exception ignored) {
            // 抽取结果损坏时按“没有结论”处理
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
