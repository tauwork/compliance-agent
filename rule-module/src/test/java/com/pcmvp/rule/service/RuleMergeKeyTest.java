package com.pcmvp.rule.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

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
        String a = RuleMergeKey.familyKey("lease", "PATH_GATE", "THRESHOLD", "集体资产对外招租", area);
        String b = RuleMergeKey.familyKey("lease", "PATH_GATE", "THRESHOLD", "集体资产对外招租", rent);
        assertEquals(a, b);
    }

    @Test
    void differentScopeFieldSplitsFamily() {
        String normal = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        String special = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"},"
                + "{\"field\":\"entity_type\",\"op\":\"in\",\"value\":[\"UNHOOKED\"]},"
                + "{\"field\":\"platform_type\",\"op\":\"neq\",\"value\":\"THIRD_PARTY\"}]";
        String a = RuleMergeKey.familyKey("lease", "PATH_GATE", "THRESHOLD", "物业出租", normal);
        String b = RuleMergeKey.familyKey("lease", "PATH_GATE", "THRESHOLD", "物业出租", special);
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
    void tierComesFromOwnerMetadata() {
        assertEquals(RuleMergeKey.PUBLIC, RuleMergeKey.tier(null));
        assertEquals(RuleMergeKey.PUBLIC, RuleMergeKey.tier(" "));
        assertEquals(RuleMergeKey.COMPANY, RuleMergeKey.tier("某公司"));
    }
}
