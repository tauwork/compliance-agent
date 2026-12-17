package com.pcmvp.audit.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.domain.Declaration;
import com.pcmvp.audit.domain.DeclarationMaterial;
import com.pcmvp.audit.domain.GuaranteeDeclaration;
import com.pcmvp.audit.domain.InspectionFinding;
import com.pcmvp.audit.domain.InspectionRun;
import com.pcmvp.audit.domain.LeaseDeclaration;
import com.pcmvp.audit.mapper.DeclarationMaterialMapper;
import com.pcmvp.audit.mapper.InspectionFindingMapper;
import com.pcmvp.audit.mapper.InspectionRunMapper;
import com.pcmvp.audit.domain.PrecheckOpinion;
import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.AuditVerdict;
import com.pcmvp.audit.review.PredicateDerivedEvaluator;
import com.pcmvp.rule.model.LeaseSegment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 全量巡检：把已入库申报按当前生效规则再扫一遍。
 * 判定与前置预审共用同一解释器；已存在的风险事件不重复写入。
 */
@Service
public class InspectionService {

    private static final Logger log = LoggerFactory.getLogger(InspectionService.class);
    private static final Set<String> SCOPES = Set.of("all", "asset", "guarantee", "lease");

    private final PrecheckService assetPrecheck;
    private final GuaranteePrecheckService guaranteePrecheck;
    private final LeasePrecheckService leasePrecheck;
    private final AuditEngine engine;
    private final PrecheckSupport support;
    private final HashChainService chain;
    private final InspectionRunMapper runMapper;
    private final InspectionFindingMapper findingMapper;
    private final DeclarationMaterialMapper materialMapper;
    private final PredicateDerivedEvaluator predicateDerived;
    private final ObjectMapper om = new ObjectMapper();

    public InspectionService(PrecheckService assetPrecheck, GuaranteePrecheckService guaranteePrecheck,
                             LeasePrecheckService leasePrecheck, AuditEngine engine,
                             PrecheckSupport support, HashChainService chain,
                             InspectionRunMapper runMapper, InspectionFindingMapper findingMapper,
                             DeclarationMaterialMapper materialMapper,
                             PredicateDerivedEvaluator predicateDerived) {
        this.assetPrecheck = assetPrecheck;
        this.guaranteePrecheck = guaranteePrecheck;
        this.leasePrecheck = leasePrecheck;
        this.engine = engine;
        this.support = support;
        this.chain = chain;
        this.runMapper = runMapper;
        this.findingMapper = findingMapper;
        this.materialMapper = materialMapper;
        this.predicateDerived = predicateDerived;
    }

    @Transactional
    public Map<String, Object> run(String scenario, String leaseSegment) {
        long start = System.currentTimeMillis();
        String scope = scenario == null || scenario.isBlank() ? "all" : scenario;
        if (!SCOPES.contains(scope)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "场景仅支持 all/asset/guarantee/lease");
        }
        LeaseSegment only = LeaseSegment.parse(leaseSegment);
        log.info("inspection start scope={} segment={}", scope, only);
        List<InspectionFinding> rows = new ArrayList<>();
        int newRisks = 0;
        if ("all".equals(scope) || "asset".equals(scope)) {
            newRisks += scanAssets(rows);
        }
        if ("all".equals(scope) || "guarantee".equals(scope)) {
            newRisks += scanGuarantees(rows);
        }
        if ("all".equals(scope) || "lease".equals(scope)) {
            newRisks += scanLeases(rows, only);
        }

        int red = 0, yellow = 0, pass = 0;
        for (InspectionFinding row : rows) {
            if ("RED".equals(row.getResult())) red++;
            else if ("YELLOW".equals(row.getResult())) yellow++;
            else if ("PASS".equals(row.getResult())) pass++;
        }
        InspectionRun run = new InspectionRun();
        run.setScenario(scope);
        run.setLeaseSegment(only == null ? null : only.name());
        run.setScanned(rows.size());
        run.setHitDecls(red + yellow);
        run.setRedCount(red);
        run.setYellowCount(yellow);
        run.setPassCount(pass);
        run.setNewRisks(newRisks);
        run.setCreatedAt(LocalDateTime.now());
        runMapper.insert(run);
        for (InspectionFinding row : rows) {
            row.setRunId(run.getId());
            findingMapper.insert(row);
        }
        chain.append("INSP-" + run.getId(), "INSPECTION", "scan", String.valueOf(run.getId()),
                Map.of("scenario", scope, "scanned", rows.size(), "hitDecls", red + yellow, "newRisks", newRisks));
        log.info("inspection completed runId={} scope={} segment={} scanned={} red={} yellow={} pass={} newRisks={} cost={}ms",
                run.getId(), scope, only, rows.size(), red, yellow, pass, newRisks,
                System.currentTimeMillis() - start);
        return detail(run.getId());
    }

    public List<InspectionRun> list() {
        return runMapper.selectList(new LambdaQueryWrapper<InspectionRun>().orderByDesc(InspectionRun::getId));
    }

    public Map<String, Object> detail(Long id) {
        InspectionRun run = runMapper.selectById(id);
        if (run == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "巡检批次不存在");
        List<InspectionFinding> rows = findingMapper.selectList(new LambdaQueryWrapper<InspectionFinding>()
                .eq(InspectionFinding::getRunId, id)
                .orderByAsc(InspectionFinding::getId));
        List<Map<String, Object>> findings = new ArrayList<>();
        for (InspectionFinding row : rows) {
            findings.add(toView(row));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run", run);
        out.put("findings", findings);
        return out;
    }

    private int scanAssets(List<InspectionFinding> rows) {
        int created = 0;
        for (Declaration d : assetPrecheck.declarations()) {
            Map<String, Object> fact = replay(d.getId(), "asset", assetPrecheck.normalize(d));
            AuditVerdict verdict = engine.judgeForm("asset", fact, null);
            created += support.createRiskEvents(d.getDeclNo(), d.getAssetName(), fact, verdict.hits(), null);
            rows.add(finding("asset", d.getDeclNo(), d.getAssetName(), verdict, assetForm(d), null));
        }
        return created;
    }

    private int scanGuarantees(List<InspectionFinding> rows) {
        int created = 0;
        for (GuaranteeDeclaration d : guaranteePrecheck.declarations()) {
            Map<String, Object> fact = replay(d.getId(), "guarantee", guaranteePrecheck.normalize(d));
            AuditVerdict verdict = engine.judgeForm("guarantee", fact, null);
            created += support.createRiskEvents(d.getDeclNo(), "对外担保：" + d.getGuaranteeee(), fact,
                    verdict.hits(), null);
            rows.add(finding("guarantee", d.getDeclNo(), d.getGuaranteeee(), verdict, guaranteeForm(d), null));
        }
        return created;
    }

    /**
     * 租赁巡检按申报单自身条线判定，两条线都跑；指定条线时只扫该条线。
     * 条线缺失的脏数据跳过并留痕，不让整轮巡检中止。
     */
    private int scanLeases(List<InspectionFinding> rows, LeaseSegment only) {
        int created = 0;
        for (LeaseDeclaration d : leasePrecheck.declarations()) {
            LeaseSegment segment = LeaseSegment.parse(d.getLeaseSegment());
            if (segment == null) {
                log.warn("inspection skipped: declaration without lease segment declNo={}", d.getDeclNo());
                continue;
            }
            if (only != null && only != segment) {
                continue;
            }
            Map<String, Object> fact = replay(d.getId(), "lease", leasePrecheck.normalize(d));
            if (predicateDerived != null) {
                predicateDerived.evaluate(fact);
            }
            fact.put("lease_segment", segment.name());
            // 材料核对事实以 declaration_material 行数据为准（快照/normalize 均不含 M 规则事实）
            fact.putAll(MaterialRowWriter.factsOfRows(materialMapper.selectList(
                    new LambdaQueryWrapper<DeclarationMaterial>()
                            .eq(DeclarationMaterial::getDeclarationId, d.getId())
                            .eq(DeclarationMaterial::getDeclKind, "lease"))));
            AuditVerdict verdict = engine.judgeForm("lease", fact, segment.name());
            created += support.createRiskEvents(d.getDeclNo(), "资产租赁：" + d.getAssetName(), fact,
                    verdict.hits(), segment.name());
            rows.add(finding("lease", d.getDeclNo(), d.getAssetName(), verdict, leaseForm(d), segment.name()));
        }
        return created;
    }

    private Map<String, Object> replay(Long declarationId, String scenario, Map<String, Object> fallback) {
        PrecheckOpinion opinion = support.opinionLatest(declarationId, scenario);
        if (opinion == null || opinion.getFactSnapshot() == null || opinion.getFactSnapshot().isBlank()) {
            return fallback;
        }
        Map<String, Object> stored = read(opinion.getFactSnapshot(), new TypeReference<Map<String, Object>>() {});
        return stored == null ? fallback : stored;
    }

    private InspectionFinding finding(String scenario, String declNo, String subject,
                                      AuditVerdict verdict, Map<String, Object> form, String leaseSegment) {
        InspectionFinding row = new InspectionFinding();
        row.setScenario(scenario);
        row.setLeaseSegment(leaseSegment);
        row.setDeclNo(declNo);
        row.setSubject(subject);
        row.setResult(verdict.result());
        row.setHits(verdict.hitsJson());
        try {
            row.setFormSnapshot(om.writeValueAsString(form));
        } catch (Exception e) {
            log.warn("serialize inspection form failed scenario={} declNo={}", scenario, declNo, e);
            row.setFormSnapshot("{}");
        }
        return row;
    }

    private Map<String, Object> toView(InspectionFinding row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("scenario", row.getScenario());
        view.put("leaseSegment", row.getLeaseSegment());
        view.put("declNo", row.getDeclNo());
        view.put("subject", row.getSubject());
        view.put("result", row.getResult());
        view.put("hits", read(row.getHits(), new TypeReference<List<Map<String, Object>>>() {}));
        view.put("form", read(row.getFormSnapshot(), new TypeReference<Map<String, Object>>() {}));
        return view;
    }

    private <T> T read(String json, TypeReference<T> type) {
        try {
            return om.readValue(json == null ? "null" : json, type);
        } catch (Exception e) {
            log.warn("parse inspection json failed", e);
            return null;
        }
    }

    private Map<String, Object> assetForm(Declaration d) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("assetName", d.getAssetName());
        f.put("assetCategory", d.getAssetCategory());
        f.put("bookValue", num(d.getBookValue()));
        f.put("appraisedValue", num(d.getAppraisedValue()));
        f.put("assessmentDate", d.getAssessmentDate() == null ? null : d.getAssessmentDate().toString());
        f.put("disposalMode", d.getDisposalMode());
        f.put("exemption", Boolean.TRUE.equals(d.getExemption()));
        f.put("resolutionNo", d.getResolutionNo());
        f.put("listingPrice", num(d.getListingPrice()));
        f.put("dealPrice", num(d.getDealPrice()));
        return f;
    }

    private Map<String, Object> guaranteeForm(GuaranteeDeclaration d) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("guaranteeee", d.getGuaranteeee());
        f.put("guaranteeType", d.getGuaranteeType());
        f.put("guaranteeAmount", num(d.getGuaranteeAmount()));
        f.put("balanceRatio", num(d.getBalanceRatio()));
        f.put("guaranteeeeRating", d.getGuaranteeeeRating());
        f.put("isHoldingSub", Boolean.TRUE.equals(d.getIsHoldingSub()));
        f.put("counterGuarantee", Boolean.TRUE.equals(d.getCounterGuarantee()));
        f.put("resolutionNo", d.getResolutionNo());
        return f;
    }

    private Map<String, Object> leaseForm(LeaseDeclaration d) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("assetName", d.getAssetName());
        f.put("assetType", d.getAssetType());
        f.put("leaseTermMonths", d.getLeaseTermMonths());
        f.put("monthlyRent", num(d.getMonthlyRent()));
        f.put("leaseMethod", d.getLeaseMethod());
        f.put("leaseTradeMethod", d.getLeaseTradeMethod());
        f.put("singleSourceSupport", d.getSingleSourceSupport());
        f.put("directAgreementSupport", d.getDirectAgreementSupport());
        f.put("nonpublicReason", d.getNonpublicReason());
        f.put("nonpublicSupport", d.getNonpublicSupport());
        f.put("entityType", d.getEntityType());
        f.put("appraisedRent", num(d.getAppraisedRent()));
        f.put("depositAmount", num(d.getDepositAmount()));
        f.put("rentArrears", num(d.getRentArrears()));
        f.put("extensionMonths", d.getExtensionMonths());
        f.put("rentAdjustClause", Boolean.TRUE.equals(d.getRentAdjustClause()));
        f.put("subleaseClause", Boolean.TRUE.equals(d.getSubleaseClause()));
        f.put("subleaseSupport", d.getSubleaseSupport());
        f.put("supervisorApprovalNo", d.getSupervisorApprovalNo());
        f.put("fiscalFilingNo", d.getFiscalFilingNo());
        f.put("investorApprovalNo", d.getInvestorApprovalNo());
        f.put("cityApprovalNo", d.getCityApprovalNo());
        f.put("leaseAreaSqm", num(d.getLeaseAreaSqm()));
        f.put("annualRent", num(d.getAnnualRent()));
        f.put("propertyStatus", d.getPropertyStatus());
        f.put("fundingSource", d.getFundingSource());
        f.put("coownerConsent", Boolean.TRUE.equals(d.getCoownerConsent()));
        f.put("propertyUse", d.getPropertyUse());
        f.put("platformType", d.getPlatformType());
        f.put("bidBaseType", d.getBidBaseType());
        f.put("appraisalFilingNo", d.getAppraisalFilingNo());
        f.put("bidderCount", d.getBidderCount());
        f.put("publicNoticeDays", d.getPublicNoticeDays());
        f.put("originalBaseRent", num(d.getOriginalBaseRent()));
        f.put("priceCutRatio", num(d.getPriceCutRatio()));
        f.put("cumulativePriceCut", num(d.getCumulativePriceCut()));
        f.put("priceBelowExplanation", Boolean.TRUE.equals(d.getPriceBelowExplanation()));
        f.put("decisionMeeting", d.getDecisionMeeting());
        f.put("subleaseOccurred", Boolean.TRUE.equals(d.getSubleaseOccurred()));
        f.put("publicWelfareTerms", Boolean.TRUE.equals(d.getPublicWelfareTerms()));
        f.put("annualFilingNo", d.getAnnualFilingNo());
        f.put("contractEndDate", d.getContractEndDate() == null ? null : d.getContractEndDate().toString());
        f.put("specialCaseNote", Boolean.TRUE.equals(d.getSpecialCaseNote()));
        f.put("internalDecisionNo", d.getInternalDecisionNo());
        f.put("contractType", d.getContractType());
        f.put("bearsOperatingRisk", Boolean.TRUE.equals(d.getBearsOperatingRisk()));
        f.put("revenueMode", d.getRevenueMode());
        f.put("propertyType", d.getPropertyType());
        f.put("tenantType", d.getTenantType());
        f.put("isSupportingCommercial", Boolean.TRUE.equals(d.getIsSupportingCommercial()));
        f.put("approvalDate", d.getApprovalDate() == null ? null : d.getApprovalDate().toString());
        f.put("contractSignedDate", d.getContractSignedDate() == null ? null : d.getContractSignedDate().toString());
        f.put("uploadDate", d.getUploadDate() == null ? null : d.getUploadDate().toString());
        f.put("internalDecisionDone", d.getInternalDecisionDone());
        f.put("ownershipProofType", d.getOwnershipProofType());
        f.put("officeAffairsOpinionNo", d.getOfficeAffairsOpinionNo());
        f.put("qualificationConditions", d.getQualificationConditions());
        f.put("legalReviewNo", d.getLegalReviewNo());
        f.put("propertyCoowned", d.getPropertyCoowned());
        f.put("nonpublicTenantProof", d.getNonpublicTenantProof());
        f.put("nonpublicIntentAgreement", d.getNonpublicIntentAgreement());
        return f;
    }

    private static Double num(BigDecimal v) {
        return v == null ? null : v.doubleValue();
    }
}
