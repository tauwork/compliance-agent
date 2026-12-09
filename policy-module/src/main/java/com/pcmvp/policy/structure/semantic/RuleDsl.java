package com.pcmvp.policy.structure.semantic;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 把模式条件写成预审使用的 JSON 条件数组。 */
public final class RuleDsl {

    private RuleDsl() {
    }

    public record Term(String field, String op, String value) {
    }

    public static Object typed(String raw) {
        if (raw == null) {
            return "";
        }
        if ("true".equalsIgnoreCase(raw)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(raw)) {
            return Boolean.FALSE;
        }
        if (raw.matches("-?\\d+")) {
            return Long.parseLong(raw);
        }
        if (raw.matches("-?\\d+\\.\\d+")) {
            return Double.parseDouble(raw);
        }
        return raw;
    }

    public static String json(ObjectMapper json, List<Term> terms) {
        List<Map<String, Object>> conds = new ArrayList<>();
        for (Term term : terms) {
            Map<String, Object> cond = new LinkedHashMap<>();
            cond.put("field", term.field());
            cond.put("op", term.op());
            cond.put("value", typed(term.value()));
            conds.add(cond);
        }
        try {
            return json.writeValueAsString(conds);
        } catch (Exception e) {
            throw new IllegalStateException("rule dsl serialize failed", e);
        }
    }
}
