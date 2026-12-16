package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.domain.Policy;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 政策适用维度判定：条线内部再按主体类型 / 地域 / 物业范围判断政策是否在场。
 *
 * <p>适用维度是政策自身的数据（policy 表三列），不是配置，也不写政策 ID：
 * 维度值为空表示该维度不限；申报事实缺失时该政策不入场并给出可读原因，避免把不适用的政策规则误报到单据上。
 * 排除结果随判定一起输出，供决策视图展示「本单不适用」的政策与原因。
 */
@Component
public class PolicyApplicability {

    /** 政策因适用维度不在场。 */
    public record Excluded(long policyId, String policyTitle, String dimension, String reason) {

        public Map<String, Object> toMap() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("policyId", policyId);
            row.put("policyTitle", policyTitle);
            row.put("dimension", dimension);
            row.put("reason", reason);
            return row;
        }
    }

    /** 政策在本单是否因适用维度不在场；在场返回空。 */
    public Optional<Excluded> excluded(Policy policy, Map<String, Object> fact) {
        if (policy == null) {
            return Optional.empty();
        }
        String subject = check(policy.getApplicableSubjectTypes(), text(fact, "subject_type"), "主体类型");
        if (subject != null) {
            return Optional.of(new Excluded(policy.getId(), policy.getTitle(), "subject_type", subject));
        }
        String jurisdiction = check(policy.getApplicableJurisdictions(), text(fact, "jurisdiction"), "地域");
        if (jurisdiction != null) {
            return Optional.of(new Excluded(policy.getId(), policy.getTitle(), "jurisdiction", jurisdiction));
        }
        String scope = check(policy.getApplicablePropertyScopes(), text(fact, "property_scope"), "物业范围");
        if (scope != null) {
            return Optional.of(new Excluded(policy.getId(), policy.getTitle(), "property_scope", scope));
        }
        return Optional.empty();
    }

    /** 返回不在场原因；null 表示该维度通过。 */
    private static String check(String declared, String actual, String label) {
        List<String> allowed = split(declared);
        if (allowed.isEmpty()) {
            return null;
        }
        if (actual.isBlank()) {
            return "申报未填写" + label + "，无法判定该政策是否适用";
        }
        for (String value : allowed) {
            if (value.equalsIgnoreCase(actual)) {
                return null;
            }
        }
        return "申报" + label + "为「" + actual + "」，不在该政策适用范围内（限：" + String.join("、", allowed) + "）";
    }

    private static List<String> split(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split("[,，]")) {
            String value = part.trim();
            if (!value.isEmpty()) {
                out.add(value);
            }
        }
        return out;
    }

    private static String text(Map<String, Object> fact, String key) {
        Object value = fact == null ? null : fact.get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }
}
