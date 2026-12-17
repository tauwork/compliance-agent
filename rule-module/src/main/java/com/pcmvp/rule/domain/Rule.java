package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;

/** 审计规则：政策条款 → 规则DSL（JSON条件数组，全部AND）。状态流转：draft→trial→published/rejected */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule")
public class Rule {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String code;

    private String name;

    /** 命中后是否需人工复核：true=命中转人工复核（黄），false=命中即确定违规（红）。 */
    private Boolean reviewRequired;

    private String dsl;

    private String clauseRef;     // 依据条款（如：演示办法第8条）

    private String scenario;      // 场景隔离：asset/guarantee/lease（评估按场景过滤，防跨场景误命中）

    /** 租赁条线：GOVERNMENT / COLLECTIVE；租赁规则必填，非租赁为空 */
    private String leaseSegment;

    private Long setId;           // 所属规则集（整理用，不参与判定）

    private Long clauseId;        // 关联条款ID（拆解链路发布时回填，M2）

    private Long itemId;           // 关联条款项ID（条内分项）

    private String ruleKind;       // FACT/PREDICATE/AGGREGATE/PROCEDURE/MANUAL

    /** 历史字段：规则挂接的判定点（判定点体系已下线，列保留、不再校验或展示） */
    private String decisionPoint;

    /** 历史字段：判定点下的角色（判定点体系已下线，列保留、不再校验或展示） */
    private String decisionRole;

    private String dedupeKey;      // scenario + normalized dsl，用于重复规则识别

    /** 同一义务的语义键；同一键下的多条规则是分支，用户侧按家族聚合展示。 */
    private String mergeKey;

    /** 家族内分支序号。 */
    private Integer branchNo;

    /** 是否参与判定；被合并的规则置 false 并写 mergedInto。 */
    private Boolean effective;

    /** 被合并到的目标规则 ID。 */
    private Long mergedInto;

    /** PUBLIC=公共属性，COMPANY=公司制度。 */
    private String tier;

    /** 公司制度的归属主体键；公共规则为空。 */
    private String ownerCompanyKey;

    private String status;        // draft/trial/published/rejected

    private Boolean enabled;

    private Long version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /** 生成时的原文依据片段，仅用于落 rule_source，不落 rule 表。 */
    @TableField(exist = false)
    private String evidenceQuote;

    /** 命中时的人工核查提示（放宽型但书分档规则的例外核查说明），仅落 rule_source，不落 rule 表。 */
    @TableField(exist = false)
    private String checkHint;

    /** 规则出处（列表展示用，非表字段，由列表接口按 rule_source 批量装配）。 */
    @TableField(exist = false)
    private List<RuleSource> sources;

    public void touch() {
        this.updatedAt = LocalDateTime.now();
        this.version = (this.version == null ? 1 : this.version) + 1;
    }
}
