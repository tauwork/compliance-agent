package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.service.RuleCoverageService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「化整为零/分割出租」规避公开招租属于行为事实，字段指南没有对应字段：
 * 含该表述的条款项不得退化为仅 lease_method 条件，必须落 missing_fact gap。
 */
class UnsupportedConductFactTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void evasionConductPhrasesDetected() {
        assertTrue(DecomposeService.containsUnsupportedConductFact(
                "符合前款所述范围的集体资产，公司原则上不得以“化整为零”等方式规避公开招租。"));
        assertTrue(DecomposeService.containsUnsupportedConductFact(
                "10000平方米以上大宗物业租赁需分割出租的，街道报备时需征询区集体资产管理局意见。"));
        assertTrue(DecomposeService.containsUnsupportedConductFact("不得以其他方式规避公开招租"));
    }

    @Test
    void normalThresholdClauseNotDetected() {
        assertFalse(DecomposeService.containsUnsupportedConductFact(
                "商业金融信息类、住宅类用途的集体资产，单宗或者一次性招租面积在3000平方米以上的；"));
        assertFalse(DecomposeService.containsUnsupportedConductFact(null));
        assertFalse(DecomposeService.containsUnsupportedConductFact(""));
    }

    @Test
    void evasionItemReturnsMissingFactGap() throws Exception {
        ClauseItem item = new ClauseItem();
        item.setItemText("符合前款所述范围的集体资产，公司原则上不得以“化整为零”等方式规避公开招租。");
        RuleCoverageService.GapInfo gap = DecomposeService.unsupportedConductFactGap(
                item, om.readTree("[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]"));
        assertNotNull(gap);
        assertEquals("missing_fact", gap.reasonCode());
        assertTrue(gap.detail().contains("缺少事实"));
    }

    @Test
    void thresholdItemHasNoUnsupportedConductGap() throws Exception {
        ClauseItem item = new ClauseItem();
        item.setItemText("商业金融信息类、住宅类用途的集体资产，单宗或者一次性招租面积在3000平方米以上的；");
        assertNull(DecomposeService.unsupportedConductFactGap(
                item, om.readTree("[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]")));
    }
}
