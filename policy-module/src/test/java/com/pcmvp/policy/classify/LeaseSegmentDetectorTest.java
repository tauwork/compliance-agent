package com.pcmvp.policy.classify;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 条线识别：标题强命中直接判定，正文同类关键词 ≥ 2 次判定，双侧都命中交人工确认，都没命中不阻断。 */
class LeaseSegmentDetectorTest {

    private final LeaseSegmentDetector detector = new LeaseSegmentDetector();

    @Test
    void titleKeywordDecides() {
        LeaseSegmentDetector.Detection detection = detector.detect("关于政府物业租赁管理的通知", "无", null);
        assertEquals("GOVERNMENT", detection.segment());
        assertEquals(0.9, detection.confidence());
        assertFalse(detection.evidence().isEmpty());
    }

    @Test
    void bodyHitsDecide() {
        LeaseSegmentDetector.Detection detection = detector.detect(
                "关于租赁管理的通知", "各行政事业单位应按本规定执行，行政事业单位物业出租须报批。", null);
        assertEquals("GOVERNMENT", detection.segment());
        assertEquals(0.7, detection.confidence());
    }

    @Test
    void bothSidesStayUnknownForManualConfirm() {
        LeaseSegmentDetector.Detection detection = detector.detect("政府物业与集体资产租赁管理规定", "", null);
        assertEquals(LeaseSegmentDetector.UNKNOWN, detection.segment());
        assertFalse(detection.warnings().isEmpty());
    }

    @Test
    void noKeywordStaysUnknown() {
        LeaseSegmentDetector.Detection detection = detector.detect("关于租赁管理的通知", "无关键词", null);
        assertEquals(LeaseSegmentDetector.UNKNOWN, detection.segment());
        assertFalse(detection.warnings().isEmpty());
    }

    @Test
    void oppositeSegmentIsBlocked() {
        LeaseSegmentDetector.Check check = detector.check("COLLECTIVE", "政府物业租赁管理办法", "", null);
        assertEquals("block", check.conflict());
        assertEquals("GOVERNMENT", check.detected());
    }

    @Test
    void sameSegmentPasses() {
        assertEquals("none", detector.check("GOVERNMENT", "政府物业租赁管理办法", "", null).conflict());
    }

    @Test
    void unknownDetectionOnlyWarns() {
        assertEquals("warning", detector.check("COLLECTIVE", "关于租赁管理的通知", "无关键词", null).conflict());
    }

    @Test
    void nonLeaseLibrarySkipsSegmentCheck() {
        assertEquals("none", detector.check(null, "政府物业租赁管理办法", "", null).conflict());
    }

    @Test
    void clauseListCountsAsBody() {
        LeaseSegmentDetector.Detection detection = detector.detect(
                "通知", "无", java.util.List.of("集体企业物业出租须经股东（代表）大会决议"));
        assertEquals("COLLECTIVE", detection.segment());
        assertTrue(detection.evidence().stream().anyMatch(item -> item.contains("集体")));
    }
}
