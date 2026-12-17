package com.pcmvp.rule.service;

import com.pcmvp.rule.domain.Rule;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 三值判定：MATCH / NO_MATCH / UNDETERMINED，抽取不到关键事实不静默判不命中。 */
class DroolsEvalServiceOutcomeTest {

    private final DroolsEvalService service = new DroolsEvalService(null, null);

    private static Rule rule(String dsl) {
        Rule r = new Rule();
        r.setCode("T-1");
        r.setName("测试规则");
        r.setReviewRequired(true);
        r.setDsl(dsl);
        return r;
    }

    @Test
    void allConditionsTrueIsMatch() {
        Rule r = rule("[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                + "{\"field\":\"original_lease_area_sqm\",\"op\":\"lt_field\",\"value\":\"lease_area_sqm\"}]");
        Map<String, Object> fact = Map.of("is_renewal", true,
                "original_lease_area_sqm", 100.0, "lease_area_sqm", 120.0);
        assertEquals(DroolsEvalService.Outcome.MATCH, service.outcome(r, fact));
    }

    @Test
    void definiteFalseIsNoMatchEvenWhenOtherFieldsMissing() {
        Rule r = rule("[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                + "{\"field\":\"original_lease_area_sqm\",\"op\":\"lt_field\",\"value\":\"lease_area_sqm\"}]");
        Map<String, Object> fact = Map.of("is_renewal", false);
        assertEquals(DroolsEvalService.Outcome.NO_MATCH, service.outcome(r, fact));
    }

    @Test
    void missingFieldWithoutDefiniteFalseIsUndetermined() {
        Rule r = rule("[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                + "{\"field\":\"has_rent_free_clause\",\"op\":\"eq\",\"value\":true}]");
        Map<String, Object> fact = new HashMap<>();
        fact.put("is_renewal", true);
        fact.put("has_rent_free_clause", null);
        assertEquals(DroolsEvalService.Outcome.UNDETERMINED, service.outcome(r, fact));
    }

    @Test
    void blankStringIsUndetermined() {
        Rule r = rule("[{\"field\":\"third_party_assessment_status\",\"op\":\"in\","
                + "\"value\":[\"NOT_PROVIDED\",\"UNQUALIFIED\"]}]");
        Map<String, Object> fact = new HashMap<>();
        fact.put("third_party_assessment_status", "  ");
        assertEquals(DroolsEvalService.Outcome.UNDETERMINED, service.outcome(r, fact));
    }

    @Test
    void ltFieldEitherSideMissingOrNonNumericIsUndetermined() {
        Rule r = rule("[{\"field\":\"original_lease_term_months\",\"op\":\"lt_field\","
                + "\"value\":\"lease_term_months\"}]");
        assertEquals(DroolsEvalService.Outcome.UNDETERMINED, service.outcome(r, Map.of("original_lease_term_months", 24)));
        assertEquals(DroolsEvalService.Outcome.UNDETERMINED,
                service.outcome(r, Map.of("original_lease_term_months", 24, "lease_term_months", "三十六")));
        assertEquals(DroolsEvalService.Outcome.UNDETERMINED,
                service.outcome(r, Map.of("original_lease_term_months", "缺失", "lease_term_months", 36)));
        assertEquals(DroolsEvalService.Outcome.NO_MATCH,
                service.outcome(r, Map.of("original_lease_term_months", 48, "lease_term_months", 36)));
    }

    @Test
    void materialConditionKeepsBooleanSemantics() {
        Rule r = rule("[{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"评估报告\"}]");
        assertEquals(DroolsEvalService.Outcome.MATCH, service.outcome(r, Map.of()));
        assertEquals(DroolsEvalService.Outcome.NO_MATCH,
                service.outcome(r, Map.of("material:评估报告", true)));
    }

    @Test
    void emptyDslNeverMatches() {
        Rule r = rule("[]");
        assertEquals(DroolsEvalService.Outcome.NO_MATCH, service.outcome(r, Map.of()));
    }

    @Test
    void inAndNotInArraysFollowSameSemantics() {
        List<Map<String, Object>> conds = List.of(Map.of("field", "third_party_assessment_status",
                "op", "in", "value", List.of("NOT_PROVIDED", "UNQUALIFIED")));
        assertEquals(DroolsEvalService.Outcome.MATCH,
                service.outcome(conds, Map.of("third_party_assessment_status", "NOT_PROVIDED")));
        assertEquals(DroolsEvalService.Outcome.NO_MATCH,
                service.outcome(conds, Map.of("third_party_assessment_status", "QUALIFIED")));
    }
}
