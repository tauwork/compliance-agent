package com.pcmvp.policy.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 政策法规（M2接入AI拆解流水线） */
@Getter
@Setter
@NoArgsConstructor
@TableName("policy")
public class Policy {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long libraryId;

    private String title;

    private String docNo;

    private String issuer;

    private LocalDate effectDate;

    private LocalDate expireDate;

    /** effective / expired，按失效日期计算，不入库。 */
    @TableField(exist = false)
    private String validity;

    private String version;

    private String status;   // draft/decomposing/decomposed

    /** unknown/single/composite：综合政策可同时产生多个业务域的规则 */
    private String classification;

    private String sourceText;

    /** 归一化正文 SHA-256：入库去重（L1），由 PolicyDedupService 计算 */
    private String contentHash;

    /** 归一化正文 SimHash：近似重复提示（L2） */
    private Long contentSimhash;

    /**
     * 仅创建请求使用：L2/L3 命中后，用户坚持入库时填写的原因。
     * <p>WRITE_ONLY：允许请求体传入，但不会出现在任何响应里；也不落库。
     */
    @TableField(exist = false)
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String dedupReason;

    /** 归属企业全称：企业租赁制度类政策专用，公共政策为 NULL；由标题解析填充，允许人工修正 */
    private String ownerCompany;

    /** 归属企业核心字号（解析产物），企业制度在场匹配用 */
    private String ownerCompanyKey;

    /** paste/md/txt/docx/pdf/ocr，粘贴入库为 paste */
    private String sourceType;

    /** 对应的 policy_source_file.id；粘贴政策为空 */
    private Long sourceFileId;

    /** 租赁条线：从所属子库继承，非租赁政策为空 */
    private String leaseSegment;

    /** 适用主体类型，逗号分隔；空表示不限。条线内部再按主体判定政策是否在场。 */
    private String applicableSubjectTypes;

    /** 适用地域，逗号分隔；空表示不限。 */
    private String applicableJurisdictions;

    /** 适用物业范围，逗号分隔；空表示不限。 */
    private String applicablePropertyScopes;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
