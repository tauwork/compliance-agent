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
import java.util.List;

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
    /** 交易方式：OPEN_BIDDING/AUCTION/COMPETITIVE_NEGOTIATION/SINGLE_SOURCE_NEGOTIATION/DIRECT_AGREEMENT/OTHER；与 leaseMethod 独立 */
    private String leaseTradeMethod;
    /** 单一来源谈判合法例外的通用证明材料事实：COMPLETE / MISSING。 */
    private String singleSourceSupport;
    /** 直接协议合法例外的通用证明材料事实：COMPLETE / MISSING。 */
    private String directAgreementSupport;
    private String nonpublicReason;      // R1..R6 / UNSPECIFIED
    private String nonpublicSupport;     // COMPLETE / MISSING
    private String entityType;           // GENERAL / UNHOOKED / INST_ENTERPRISE
    private BigDecimal depositAmount;
    private BigDecimal rentArrears;
    private BigDecimal appraisedRent;
    private Integer extensionMonths;
    private Boolean rentAdjustClause;
    private Boolean subleaseClause;
    /** 同意承租人转租、分租合法例外的通用证明材料事实：COMPLETE / MISSING。 */
    private String subleaseSupport;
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

    /** 附件抽取来源与备注：LLM / RULE / MANUAL（抽取面板展示用）。 */
    private String extractionSource;
    private String extractionNote;

    private String internalDecisionDone;
    private String ownershipProofType;
    private String officeAffairsOpinionNo;
    private Boolean qualificationConditions;
    private String legalReviewNo;

    /** 条件事实字段：规则 D-16-182/214/215（共有产权/非公开主体证明/意向协议）仍在使用。 */
    private Boolean propertyCoowned;
    private Boolean nonpublicTenantProof;
    private Boolean nonpublicIntentAgreement;

    /** 申报主体类型：GOVERNMENT_UNIT / COLLECTIVE_ENTERPRISE。政策适用判定的事实来源，空则该维度不筛选。 */
    private String subjectType;

    /** 申报所在地域，如南山区、深圳市本级。空则该维度不筛选。 */
    private String jurisdiction;

    /** 物业范围：GOVERNMENT_PROPERTY / COLLECTIVE_PROPERTY。空则该维度不筛选。 */
    private String propertyScope;

    /** 提交时随表单带来的材料核对行，经 MaterialRowWriter 写入 declaration_material，不入申报表。 */
    @TableField(exist = false)
    private java.util.List<MaterialCheckRow> materialRows;

    private String submitter;

    private String status;

    /** 本次申报的租赁条线：GOVERNMENT / COLLECTIVE，预审必填 */
    private String leaseSegment;

    /** 本次租赁是否为续租/续签合同；续租 true，新签 false（对应已有 is_renewal 列，默认 false） */
    private Boolean isRenewal = false;

    /** 原租赁合同（上一轮租赁合同）约定的出租面积（㎡）；NULL 表示未抽取到 */
    private BigDecimal originalLeaseAreaSqm;

    /** 原租赁合同（上一轮租赁合同）约定的出租期限（月）；NULL 表示未抽取到 */
    private Integer originalLeaseTermMonths;

    /** 本次租赁合同是否约定免租期；NULL 表示未抽取到（不得默认 false） */
    private Boolean hasRentFreeClause;

    /** 第三方评估报告核验状态：QUALIFIED/NOT_PROVIDED/UNQUALIFIED/UNVERIFIABLE */
    private String thirdPartyAssessmentStatus;

    /** 预审提交时的附件槽位清单，仅用于入口准入校验，不落库 */
    @TableField(exist = false)
    private List<String> attachmentSlots;

    private LocalDateTime createdAt;
}
