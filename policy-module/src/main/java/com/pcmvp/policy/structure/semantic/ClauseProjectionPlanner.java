package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.structure.parser.DocumentNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * clause_item 投影计划。只描述 upsert / inactive，不执行写入，也没有 DELETE。
 *
 * <p>生产切换仍关闭：在独立门禁通过并且明确打开写入开关之前，不要调用任何写 clause_item 的实现。
 */
public final class ClauseProjectionPlanner {

    public enum Action {
        UPSERT,
        INACTIVATE
    }

    public record Op(Action action, String nodeKey, String role) {
    }

    private ClauseProjectionPlanner() {
    }

    public static List<Op> plan(List<DocumentNode> nodes, Map<String, String> roles,
                                Set<String> existingActiveNodeKeys) {
        Set<String> clausesWithItems = new LinkedHashSet<>();
        for (DocumentNode node : nodes) {
            if (DocumentNode.ITEM.equals(node.nodeType()) || DocumentNode.SUBITEM.equals(node.nodeType())) {
                clausesWithItems.add(node.clauseKey());
            }
        }
        Set<String> projected = new LinkedHashSet<>();
        List<Op> ops = new ArrayList<>();
        for (DocumentNode node : nodes) {
            if (!projectable(node, clausesWithItems)) {
                continue;
            }
            projected.add(node.nodeKey());
            ops.add(new Op(Action.UPSERT, node.nodeKey(),
                    roles == null ? null : roles.get(node.nodeKey())));
        }
        if (existingActiveNodeKeys != null) {
            for (String key : existingActiveNodeKeys) {
                if (!projected.contains(key)) {
                    ops.add(new Op(Action.INACTIVATE, key, null));
                }
            }
        }
        return ops;
    }

    public static Map<String, String> rolesOf(SemanticResult result) {
        Map<String, String> roles = new LinkedHashMap<>();
        if (result != null) {
            for (RoleAssignment role : result.roles()) {
                roles.put(role.nodeKey(), role.role());
            }
        }
        return roles;
    }

    private static boolean projectable(DocumentNode node, Set<String> clausesWithItems) {
        // 条里已经有项时，独立段落（备案段、禁止尾段）仍然要单独成片，不能丢掉。
        return DocumentNode.ITEM.equals(node.nodeType())
                || DocumentNode.SUBITEM.equals(node.nodeType())
                || DocumentNode.PARAGRAPH.equals(node.nodeType());
    }
}
