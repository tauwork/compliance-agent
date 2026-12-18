package com.pcmvp.rule.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 合并判定中的「申报材料名」与「应写明内容」语义等价扩展点。
 *
 * <p>只在结构性条件已经一致、仅 declaration_material 的材料名或 content 文本不同时使用；
 * 未提供实现、调用失败或返回不确定时一律按不等价处理（保持 INCOMPARABLE）。
 * 只服务合并判定，不改变规则 DSL、入库去重与命中执行。
 */
public interface ContentEquivalence {

    /** 同一材料名下的两条应写明内容。 */
    record Query(String material, String leftContent, String rightContent) {
    }

    /** 两条申报材料名。 */
    record MaterialQuery(String leftMaterial, String rightMaterial) {
    }

    /** 两条 content 是否语义等价；未命中缓存且模型不可用时返回 false。 */
    boolean equivalent(String material, String leftContent, String rightContent);

    /** 两条材料名是否指同一份材料；未提供语义实现时保持字面相等。 */
    default boolean materialEquivalent(String leftMaterial, String rightMaterial) {
        return Objects.equals(trim(leftMaterial), trim(rightMaterial));
    }

    /** 批量预取，减少一次列表加载内的模型调用次数；默认不做任何事。 */
    default void prefetch(List<Query> queries) {
    }

    /** 批量预取材料名等价判定；默认不做任何事。 */
    default void prefetchMaterials(List<MaterialQuery> queries) {
    }

    /**
     * 提取两条 DSL 中同一材料名、同一操作符下，content 文本不同的待判定对。
     * 其他条件是否一致由严格度比较负责，这里只收集候选，多余的查询不会影响判定结果。
     */
    static List<Query> between(String leftDsl, String rightDsl) {
        List<Query> out = new ArrayList<>();
        List<JsonNode> left = RuleMergeKey.conditions(leftDsl);
        List<JsonNode> right = RuleMergeKey.conditions(rightDsl);
        for (JsonNode l : left) {
            if (!"declaration_material".equals(l.path("field").asText(""))) continue;
            String op = l.path("op").asText("");
            String material = l.path("value").asText("").trim();
            String leftContent = l.path("content").asText("").trim();
            if (material.isEmpty() || leftContent.isEmpty()) continue;
            for (JsonNode r : right) {
                if (!"declaration_material".equals(r.path("field").asText(""))) continue;
                if (!op.equals(r.path("op").asText(""))) continue;
                if (!material.equals(r.path("value").asText("").trim())) continue;
                String rightContent = r.path("content").asText("").trim();
                if (rightContent.isEmpty() || rightContent.equals(leftContent)) continue;
                out.add(new Query(material, leftContent, rightContent));
            }
        }
        return out;
    }

    /**
     * 提取两条 DSL 中不同的材料名对，用于批量预取材料名语义等价判定。
     * 其他条件是否一致由严格度比较负责，这里只收集候选。
     */
    static List<MaterialQuery> betweenMaterials(String leftDsl, String rightDsl) {
        List<MaterialQuery> out = new ArrayList<>();
        List<String> leftNames = materialNames(leftDsl);
        List<String> rightNames = materialNames(rightDsl);
        for (String left : leftNames) {
            for (String right : rightNames) {
                if (!left.equals(right)) out.add(new MaterialQuery(left, right));
            }
        }
        return out;
    }

    static List<String> materialNames(String dsl) {
        List<String> out = new ArrayList<>();
        for (JsonNode c : RuleMergeKey.conditions(dsl)) {
            if (!"declaration_material".equals(c.path("field").asText(""))) continue;
            String name = trim(c.path("value").asText(""));
            if (!name.isEmpty() && !out.contains(name)) out.add(name);
        }
        return out;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
