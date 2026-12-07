package com.pcmvp.policy.classify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.llm.DeepSeekClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class PolicyScenarioDetectorTest {

    private final PolicyScenarioDetector detector = new PolicyScenarioDetector(
            new ObjectMapper(), mock(ObjectProvider.class));

    @Test
    void titleCanIdentifySingleLeasePolicy() {
        var detection = detector.detect("深圳市本级行政事业单位政府物业出租管理办法", List.of(
                clause("C1", "第一条", "总则", "为规范政府物业出租行为", "第一章 总则")
        ));

        assertEquals("single", detection.policyType());
        assertEquals(List.of("lease"), detection.primaryDomains());
    }

    @Test
    void chaptersCanIdentifyCompositePolicy() {
        var detection = detector.detect("南山区政府物业管理办法", List.of(
                clause("C1", "第一条", "总则", "为加强政府物业监督管理", "第一章 总则"),
                clause("C2", "第三十九条", "出租", "政府物业出租参照本办法", "第十章 租赁"),
                clause("C3", "第五十四条", "处置", "政府物业的处置按产权归属办理", "第十一章 处置")
        ));

        assertEquals("composite", detection.policyType());
        assertTrue(detection.primaryDomains().contains("lease"));
        assertTrue(detection.primaryDomains().contains("asset"));
    }

    @Test
    void oneAccidentalKeywordDoesNotMakeALargeCaseComposite() {
        var clauses = new java.util.ArrayList<PolicyScenarioDetector.ClauseInput>();
        clauses.add(clause("C1", "第一条", "总则", "为加强城市更新项目管理", "第一章 总则"));
        clauses.add(clause("C2", "第二条", "职责", "相关部门按职责分工", "第一章 总则"));
        clauses.add(clause("C3", "第三条", "流程", "按城市更新流程办理", "第二章 流程"));
        clauses.add(clause("C4", "第四条", "材料", "提交项目材料", "第二章 流程"));
        clauses.add(clause("C5", "第五条", "监督", "加强监督管理", "第三章 监督"));
        clauses.add(clause("C6", "第六条", "处置", "涉及资产处置的另行规定", "第三章 监督"));
        clauses.add(clause("C7", "第七条", "附则", "本办法自印发之日起施行", "第四章 附则"));
        clauses.add(clause("C8", "第八条", "解释", "由主管部门解释", "第四章 附则"));

        var detection = detector.detect("城市更新工作手册", clauses);
        assertEquals("unknown", detection.policyType());
    }

    @Test
    void unknownWhenNoBusinessDomainIsDetected() {
        var detection = detector.detect("南山区城市更新工作手册", List.of(
                clause("C1", "一、", "办理依据", "依据城市更新暂行办法", "第一节 办理依据")
        ));

        assertEquals("unknown", detection.policyType());
        assertTrue(detection.primaryDomains().isEmpty());
    }

    private static PolicyScenarioDetector.ClauseInput clause(String ref, String no, String title,
                                                             String content, String path) {
        return new PolicyScenarioDetector.ClauseInput(ref, no, title, content, path);
    }
}
