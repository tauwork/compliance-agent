package com.pcmvp.policy.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 条内分项：款/项/句，带语义角色，是规则生成的最小单位。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("clause_item")
public class ClauseItem {

    public static final String PERMISSION = "PERMISSION";
    public static final String VIOLATION = "VIOLATION";
    public static final String OBLIGATION = "OBLIGATION";
    public static final String CONDITION = "CONDITION";
    public static final String PROCEDURE = "PROCEDURE";
    public static final String DEFINITION = "DEFINITION";
    public static final String OPEN_LIST = "OPEN_LIST";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long policyId;

    private Long clauseId;

    private Long parentId;

    /** 稳定键：policy 内唯一，如 12-1-4。 */
    private String itemKey;

    /** 展示用：第（一）项 / 1. / 第2句。 */
    private String itemNo;

    private Integer seq;

    private String itemText;

    /** PERMISSION/VIOLATION/OBLIGATION/CONDITION/PROCEDURE/DEFINITION/OPEN_LIST */
    private String role;

    private String roleReason;

    /** PERMISSION 项所属例外谓词代号（如 NONPUBLIC_LAWFUL），非例外项为空。 */
    private String predicateCode;

    private Integer pageNo;

    private Integer charStart;

    private Integer charEnd;

    private String contentHash;

    private String status;

    private LocalDateTime createdAt;
}
