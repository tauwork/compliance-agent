package com.pcmvp.policy.structure.semantic;

/** 挂在结构节点上的角色，不写回 document_node 的结构字段。 */
public record RoleAssignment(
        long policyId,
        String nodeKey,
        String role,
        String reason,
        boolean inherited,
        boolean normExpected
) {
}
