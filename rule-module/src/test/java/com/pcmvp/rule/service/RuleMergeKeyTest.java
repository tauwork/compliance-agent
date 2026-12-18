package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleMergeKeyTest {

    @Test
    void stageUsesGenericBusinessWords() {
        assertEquals("SCHEME_PUBLICITY", RuleMergeKey.stage("对招租方案进行审议并公示"));
        assertEquals("NOTICE", RuleMergeKey.stage("编制招租公告"));
        assertEquals("PLATFORM_SUBMIT", RuleMergeKey.stage("招租方案备案后向平台提交材料"));
        assertEquals("LEASING", RuleMergeKey.stage("集体资产对外招租"));
        assertEquals("LEASING", RuleMergeKey.stage("租赁管理"));
    }

    @Test
    void areaAndRentThresholdsShareOneFamily() {
        String area = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        String rent = "[{\"field\":\"monthly_rent\",\"op\":\"gte\",\"value\":50},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        String a = RuleMergeKey.familyKey("lease", "集体资产对外招租", area);
        String b = RuleMergeKey.familyKey("lease", "集体资产对外招租", rent);
        assertEquals(a, b);
    }

    @Test
    void differentScopeFieldSplitsFamily() {
        String normal = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        String special = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"},"
                + "{\"field\":\"entity_type\",\"op\":\"in\",\"value\":[\"UNHOOKED\"]},"
                + "{\"field\":\"platform_type\",\"op\":\"neq\",\"value\":\"THIRD_PARTY\"}]";
        String a = RuleMergeKey.familyKey("lease", "物业出租", normal);
        String b = RuleMergeKey.familyKey("lease", "物业出租", special);
        assertNotEquals(a, b);
    }

    @Test
    void materialDimensionIgnoresContentButConditionKeyDoesNot() {
        String a = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\",\"content\":\"财产概况\"}]";
        String b = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"招租方案\",\"content\":\"集体资产概况\"}]";
        assertEquals(RuleMergeKey.conditionDimension(a), RuleMergeKey.conditionDimension(b));
        assertNotEquals(RuleMergeKey.conditionKey(a), RuleMergeKey.conditionKey(b));
    }

    @Test
    void reviewRequiredSplitsFamilyAndBranch() {
        String dsl = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        String certain = RuleMergeKey.familyKey("lease", "物业出租", dsl, false);
        String review = RuleMergeKey.familyKey("lease", "物业出租", dsl, true);
        assertNotEquals(certain, review);
        assertTrue(certain.endsWith("REVIEW=0"));
        assertTrue(review.endsWith("REVIEW=1"));
        assertNotEquals(RuleMergeKey.branchKey("k", dsl, false), RuleMergeKey.branchKey("k", dsl, true));
        assertTrue(RuleMergeKey.branchKey("k", dsl, false).endsWith("REVIEW=0"));
        assertTrue(RuleMergeKey.branchKey("k", dsl, true).endsWith("REVIEW=1"));
    }

    @Test
    void tierComesFromOwnerMetadata() {
        assertEquals(RuleMergeKey.PUBLIC, RuleMergeKey.tier(null));
        assertEquals(RuleMergeKey.PUBLIC, RuleMergeKey.tier(" "));
        assertEquals(RuleMergeKey.COMPANY, RuleMergeKey.tier("某公司"));
    }

    @Test
    void obligationKeyReusesStageAndScopeWithoutReviewRequired() {
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                + "{\"field\":\"entity_type\",\"op\":\"in\",\"value\":[\"UNHOOKED\"]}]";
        String otherReview = "[{\"field\":\"lease_area_sqm\",\"op\":\"gt\",\"value\":5000},"
                + "{\"field\":\"entity_type\",\"op\":\"in\",\"value\":[\"UNHOOKED\"]}]";
        String a = RuleMergeKey.obligationKey("lease", "COLLECTIVE", "集体资产对外招租", dsl);
        String b = RuleMergeKey.obligationKey("lease", "COLLECTIVE", "集体资产对外招租", otherReview);
        assertEquals("lease|COLLECTIVE|LEASING|entity_type=[\"UNHOOKED\"]", a);
        assertEquals(a, b);
        assertNotEquals(a, RuleMergeKey.obligationKey("lease", "GOVERNMENT", "集体资产对外招租", dsl));
        assertNotEquals(a, RuleMergeKey.obligationKey("lease", "COLLECTIVE", "招租方案公示", dsl));
        String publicDsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        assertNotEquals(
                RuleMergeKey.obligationKey("lease", "COLLECTIVE", "集体资产对外招租", publicDsl),
                RuleMergeKey.obligationKey("lease", "COLLECTIVE", "集体资产对外招租", dsl));
    }
}
