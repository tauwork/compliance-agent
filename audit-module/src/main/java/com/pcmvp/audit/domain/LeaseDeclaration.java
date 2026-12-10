package com.pcmvp.audit.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 资产租赁申报单（场景C：资源条线，演示数据均虚构） */
@Getter
@Setter
@NoArgsConstructor
@TableName("lease_declaration")
public class LeaseDeclaration {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String declNo;

    private String assetName;

    private String assetType;       // 商铺/仓库/土地/广告位/车位

    private Integer leaseTermMonths;

    private BigDecimal monthlyRent;     // 租金（万元/月）

    // ---- 合规要件（v2） ----
    private String leaseMethod;          // PUBLIC / NON_PUBLIC
    private String nonpublicReason;      // R1..R6 / UNSPECIFIED
    private String nonpublicSupport;     // COMPLETE / MISSING
    private String entityType;           // GENERAL / UNHOOKED / INST_ENTERPRISE
    private BigDecimal depositAmount;
    private BigDecimal rentArrears;
    private BigDecimal appraisedRent;
    private Integer extensionMonths;
    private Boolean rentAdjustClause;
    private Boolean subleaseClause;
    private String supervisorApprovalNo;
    private String fiscalFilingNo;
    private String investorApprovalNo;
    private String cityApprovalNo;
    private BigDecimal leaseAreaSqm;
    private BigDecimal annualRent;

    // ---- 真实法条字段骨架（v3） ----
    private String propertyStatus;        // SEIZED/DANGEROUS/DISPUTE/COOWNER_REFUSED/OFFICE
    private String fundingSource;         // FISCAL_RENTED/FINANCE_LEASE/OWN/OTHER
    private Boolean coownerConsent;
    private String propertyUse;           // OFFICE/COMMERCIAL/RESIDENTIAL/OTHER
    private String platformType;          // SZ_PUBLIC/THIRD_PARTY/NONE
    private String tradeRecordNo;
    private String bidBaseType;           // GUIDE/APPRAISAL/LAST_CONTRACT
    private String appraisalFilingNo;
    private String planFilingNo;
    private Integer bidderCount;
    private Integer publicNoticeDays;
    private BigDecimal originalBaseRent;
    private BigDecimal priceCutRatio;
    private BigDecimal cumulativePriceCut;
    private Boolean priceBelowExplanation;
    private String decisionMeeting;       // PARTY_GROUP/OFFICE_MEETING/OTHER
    private Boolean subleaseOccurred;
    private Boolean publicWelfareTerms;
    private String annualFilingNo;
    private String changeType;            // AREA/PRICE/TERM/OTHER
    private String reapprovalNo;
    private LocalDate contractEndDate;
    private Integer daysToExpiry;
    private String internalDecisionNo;
    private Boolean specialCaseNote;
    private Boolean forceMajeureClause;

    private String contractType;
    private Boolean bearsOperatingRisk;
    private String revenueMode;
    private String propertyType;
    private String tenantType;
    private Boolean isSupportingCommercial;
    private String policyProgram;
    private LocalDate approvalDate;
    private LocalDate contractSignedDate;
    private LocalDate uploadDate;
    private String welfareAssessmentResult;

    /** 附件抽取：合同 13 项必备条款状态 JSON（FOUND/MISSING/UNKNOWN）。 */
    private String contractTermsJson;
    /** 附件抽取：第十五条(二)申报材料清单 JSON。 */
    private String materialChecklistJson;
    /** 附件抽取来源：LLM / RULE / MANUAL。 */
    private String extractionSource;
    private String extractionNote;

    private String internalDecisionDone;
    private String ownershipProofType;
    private String officeAffairsOpinionNo;
    private Boolean qualificationConditions;
    private String legalReviewNo;

    /** 第十五条（二）1 出租方案：提交状态 + 9 项内容三态。false 仅表示明确“未提交/未载明”。 */
    private Boolean materialPlanSubmitted;
    private Boolean materialPlanLocation;
    private Boolean materialPlanOwnership;
    private Boolean materialPlanStatus;
    private Boolean materialPlanReason;
    private Boolean materialPlanMethod;
    private Boolean materialPlanArea;
    private Boolean materialPlanTerm;
    private Boolean materialPlanPrice;
    private Boolean materialPlanOperation;
    /** 附件抽取：出租方案 9 项原始状态 JSON（FOUND/MISSING/UNKNOWN）。 */
    private String materialPlanJson;
    /** 第十五条（二）2 申报审批表提交状态。 */
    private Boolean materialFormSubmitted;
    /** 第十五条（二）5 其他材料。 */
    private Boolean propertyCoowned;
    private Boolean nonpublicTenantProof;
    private Boolean nonpublicIntentAgreement;

    /** 提交时随表单带来的附件文本（JSON 数组，元素为 name、text），只用于本次核查，不入库。 */
    @TableField(exist = false)
    private String attachmentTextsJson;

    /** 不落申报表。GOVERNMENT_UNIT / COLLECTIVE_ENTERPRISE，空则预审不过滤政策。 */
    @TableField(exist = false)
    private String subjectType;

    /** 不落申报表。如南山区、深圳市本级。空则不过滤地域。 */
    @TableField(exist = false)
    private String jurisdiction;

    /** 不落申报表。空时按主体补 GOVERNMENT_PROPERTY 或 COLLECTIVE_PROPERTY。 */
    @TableField(exist = false)
    private String propertyScope;

    private String submitter;

    private String status;

    private LocalDateTime createdAt;
}
