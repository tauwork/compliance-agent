package com.pcmvp.agent.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LegacyClauseSplitTest {

    @Test
    void keepsCrossReferencesInsideTheCitingArticle() {
        String text = """
                第二十二条
                履行出资人职责的机构任免下列人员：
                （一）任免国有独资企业的经理。
                第二十九条
                本法第二十二条第一款第一项规定的企业管理者，依照其规定。
                第三十条 国家出资企业合并、分立，应当遵守法律。
                国有独资企业有本法第三十条所列事项的，由出资人决定。
                """;
        assertEquals(List.of("第二十二条", "第二十九条", "第三十条"),
                DecomposeService.legacyClauseNos(text));
    }
}
