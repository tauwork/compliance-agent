package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleStrictnessTest {

    @Test
    void inclusiveBoundaryIsStricterThanExclusive() {
        String inclusive = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        String exclusive = "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(inclusive, "黄", exclusive, "黄"));
    }

    @Test
    void lowerThresholdCoversHigherThreshold() {
        String lower = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        String higher = "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":5000}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(lower, "黄", higher, "黄"));
    }

    @Test
    void enumSupersetCoversSubset() {
        String wider = "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\",\"RESIDENTIAL\"]}]";
        String narrower = "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\"]}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(wider, "黄", narrower, "黄"));
    }

    @Test
    void identicalConditionsAreEqual() {
        String dsl = "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50}]";
        assertEquals(RuleStrictness.Relation.EQUAL, RuleStrictness.compare(dsl, "黄", dsl, "黄"));
    }

    @Test
    void sameConditionHigherSeverityIsStricter() {
        String dsl = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(dsl, "红", dsl, "黄"));
    }

    @Test
    void differentMaterialContentIsIncomparable() {
        String a = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\",\"content\":\"财产概况\"}]";
        String b = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\",\"content\":\"集体资产概况\"}]";
        assertEquals(RuleStrictness.Relation.INCOMPARABLE,
                RuleStrictness.compare(a, "黄", b, "黄"));
    }

    @Test
    void differentDimensionIsIncomparable() {
        String area = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        String rent = "[{\"field\":\"monthly_rent\",\"op\":\"gte\",\"value\":50}]";
        assertEquals(RuleStrictness.Relation.INCOMPARABLE,
                RuleStrictness.compare(area, "黄", rent, "黄"));
        assertTrue(RuleMergeKey.conditionDimension(area).contains("lease_area_sqm"));
    }
}
