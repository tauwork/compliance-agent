package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;

import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleStrictnessTest {

    @Test
    void inclusiveBoundaryIsStricterThanExclusive() {
        String inclusive = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        String exclusive = "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":3000}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(inclusive, true, exclusive, true));
    }

    @Test
    void lowerThresholdCoversHigherThreshold() {
        String lower = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        String higher = "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":5000}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(lower, true, higher, true));
    }

    @Test
    void enumSupersetCoversSubset() {
        String wider = "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\",\"RESIDENTIAL\"]}]";
        String narrower = "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\"]}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(wider, true, narrower, true));
    }

    @Test
    void identicalConditionsAreEqual() {
        String dsl = "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50}]";
        assertEquals(RuleStrictness.Relation.EQUAL, RuleStrictness.compare(dsl, true, dsl, true));
    }

    @Test
    void certainViolationIsStricterThanReviewRequired() {
        String dsl = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        assertEquals(RuleStrictness.Relation.STRICTER,
                RuleStrictness.compare(dsl, false, dsl, true));
    }

    @Test
    void differentMaterialContentIsIncomparable() {
        String a = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\",\"content\":\"财产概况\"}]";
        String b = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\",\"content\":\"集体资产概况\"}]";
        assertEquals(RuleStrictness.Relation.INCOMPARABLE,
                RuleStrictness.compare(a, true, b, true));
    }

    @Test
    void equivalentMaterialContentIsEqualOnlyWithEquivalenceResolver() {
        String a = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"资产现状\"}]";
        String b = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"财产现状\"}]";
        assertEquals(RuleStrictness.Relation.INCOMPARABLE,
                RuleStrictness.compare(a, false, b, false));
        ContentEquivalence resolver = new ContentEquivalence() {
            @Override
            public boolean equivalent(String material, String leftContent, String rightContent) {
                return "书面租赁合同".equals(material)
                        && Set.of(leftContent, rightContent).equals(Set.of("资产现状", "财产现状"));
            }
        };
        assertEquals(RuleStrictness.Relation.EQUAL,
                RuleStrictness.compare(a, false, b, false, resolver));
    }

    @Test
    void equivalentMaterialNameIsEqualOnlyWithMaterialEquivalence() {
        String a = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\",\"content\":\"修缮责任\"}]";
        String b = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\",\"content\":\"修缮责任\"}]";
        assertEquals(RuleStrictness.Relation.INCOMPARABLE,
                RuleStrictness.compare(a, false, b, false));
        ContentEquivalence resolver = new ContentEquivalence() {
            @Override
            public boolean equivalent(String material, String leftContent, String rightContent) {
                return Objects.equals(leftContent, rightContent);
            }

            @Override
            public boolean materialEquivalent(String leftMaterial, String rightMaterial) {
                return Set.of(leftMaterial, rightMaterial).equals(Set.of("书面租赁合同", "租赁合同"));
            }
        };
        assertEquals(RuleStrictness.Relation.EQUAL,
                RuleStrictness.compare(a, false, b, false, resolver));
    }

    @Test
    void differentDimensionIsIncomparable() {
        String area = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        String rent = "[{\"field\":\"monthly_rent\",\"op\":\"gte\",\"value\":50}]";
        assertEquals(RuleStrictness.Relation.INCOMPARABLE,
                RuleStrictness.compare(area, true, rent, true));
        assertTrue(RuleMergeKey.conditionDimension(area).contains("lease_area_sqm"));
    }
}
