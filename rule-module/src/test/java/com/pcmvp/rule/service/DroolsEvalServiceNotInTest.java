package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * not_in 算子的解释器语义：补集判定（如「其余用途档」）；取值缺失一律 false（fail-closed）；
 * value 非数组时与 in 一致放行；与 in 互为镜像。
 */
class DroolsEvalServiceNotInTest {

    private final DroolsEvalService service = new DroolsEvalService(null, null);

    private static Map<String, Object> cond(String op, List<String> value) {
        return Map.of("field", "property_use", "op", op, "value", value);
    }

    @Test
    void notInHitsWhenOutsideList() {
        assertTrue(service.match(List.of(cond("not_in", List.of("COMMERCIAL", "RESIDENTIAL"))),
                Map.of("property_use", "OTHER")));
    }

    @Test
    void notInPassesWhenInsideList() {
        assertFalse(service.match(List.of(cond("not_in", List.of("COMMERCIAL", "RESIDENTIAL"))),
                Map.of("property_use", "RESIDENTIAL")));
    }

    @Test
    void notInFailsClosedWhenFieldMissing() {
        assertFalse(service.match(List.of(cond("not_in", List.of("COMMERCIAL", "RESIDENTIAL"))),
                Map.of()), "取值缺失不判定，保持 fail-closed");
    }

    @Test
    void notInPassesWhenValueNotArray() {
        assertTrue(service.match(List.of(Map.of("field", "property_use", "op", "not_in", "value", "OTHER")),
                Map.of("property_use", "OTHER")), "value 非数组与 in 一致放行");
    }

    @Test
    void inMirrorOfNotIn() {
        Map<String, Object> factIn = Map.of("property_use", "RESIDENTIAL");
        assertFalse(service.match(List.of(cond("not_in", List.of("COMMERCIAL", "RESIDENTIAL"))), factIn));
        assertTrue(service.match(List.of(cond("in", List.of("COMMERCIAL", "RESIDENTIAL"))), factIn));
    }
}
