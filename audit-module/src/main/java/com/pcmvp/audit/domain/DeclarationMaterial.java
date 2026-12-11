package com.pcmvp.audit.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 申报材料核对行（行级数据，材料名是行数据不是字段）。
 * 一切"应提交材料"判定的统一事实承载；预填来自 published 规则聚合，勾选由提交人填写。
 */
@Getter
@Setter
@NoArgsConstructor
@TableName("declaration_material")
public class DeclarationMaterial {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 关联 lease_declaration / declaration / guarantee_declaration 的 id。 */
    private Long declarationId;

    /** lease | asset | guarantee */
    private String declKind;

    /** 逐字来自规则（条款原文）。 */
    private String materialName;

    private Boolean required;

    /** NULL=未填报；true/false 由提交人勾选。 */
    private Boolean submitted;

    /** [{"content":"...","present":null,"note":""}] */
    private String contentsJson;

    private String note;

    private LocalDateTime createdAt;
}
