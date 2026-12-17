package com.pcmvp.agent.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 程序性「不得直接采用」表述：含该短语的条款项不作为规则点（「直接」无法用字段表达）；
 * 「可以直接采用」「直接协议方式」等其他含「直接」的可判定项不得被误伤。
 */
class DirectProcedurePhraseTest {

    @Test
    void directProhibitionItemSkipped() {
        assertTrue(DecomposeService.containsDirectProcedurePhrase(
                "本条款第（一）项、第（二）项可以单独适用；不属于本实施细则第六条规定情形的，不得直接采用单一来源谈判方式。"));
    }

    @Test
    void otherDirectMentionsNotSkipped() {
        assertFalse(DecomposeService.containsDirectProcedurePhrase(
                "公司对外出租集体资产有以下情形之一的，可以通过公共资源交易平台直接采用单一来源谈判方式进行："));
        assertFalse(DecomposeService.containsDirectProcedurePhrase(
                "公司对外出租集体资产有以下情形之一的，可以采用直接协议方式。"));
        assertFalse(DecomposeService.containsDirectProcedurePhrase(
                "对于根据本实施细则第五条、第六条规定采取单一来源谈判或直接协议方式的，街道原则上于收到备案材料之日起10个工作日内完成备案。"));
        assertFalse(DecomposeService.containsDirectProcedurePhrase(
                "公司对外出租集体资产的主要方式有公开招标、竞价、竞争性谈判、单一来源谈判、直接协议等。"));
    }

    @Test
    void blankTextNotSkipped() {
        assertFalse(DecomposeService.containsDirectProcedurePhrase(null));
        assertFalse(DecomposeService.containsDirectProcedurePhrase(""));
    }
}
