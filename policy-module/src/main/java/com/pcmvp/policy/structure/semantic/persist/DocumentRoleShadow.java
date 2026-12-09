package com.pcmvp.policy.structure.semantic.persist;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 角色 shadow。不写 clause_item.role。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("document_role_shadow")
public class DocumentRoleShadow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long runId;

    private Long policyId;

    private String nodeKey;

    private String role;

    private String roleReason;

    private Boolean inherited;

    private Boolean normExpected;
}
