package com.pcmvp.agent.chat;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatScoringTest {

    @Test
    void whitelistHitScoresThree() {
        assertEquals(3.0, ChatRecallService.score("可以进场交易", null, null, "clause",
                List.of(new ChatRecallService.Term("进场", 3.0))), 0.001);
    }

    @Test
    void bigramFallbackScoresOneAndTwoBigramsPassThreshold() {
        List<ChatRecallService.Term> one = ChatRecallService.terms("金额");
        assertEquals(1, one.size());
        assertEquals(1.0, ChatRecallService.score("金额门槛", null, null, "clause", one), 0.001);

        List<ChatRecallService.Term> two = ChatRecallService.terms("金额门槛");
        assertEquals(2, two.size());
        assertEquals(2.0, ChatRecallService.score("金额门槛", null, null, "clause", two), 0.001);
    }

    @Test
    void headingOrClauseNoMatchAddsTwo() {
        List<ChatRecallService.Term> terms = List.of(new ChatRecallService.Term("进场", 3.0));
        assertEquals(5.0, ChatRecallService.score("应进场交易", "进场豁免", null, "clause", terms), 0.001);
        assertEquals(5.0, ChatRecallService.score("应进场交易", null, "进场", "clause", terms), 0.001);
    }

    @Test
    void unitTypeFactorMakesTableAndPreambleLower() {
        List<ChatRecallService.Term> terms = List.of(new ChatRecallService.Term("进场", 3.0));
        assertEquals(2.7, ChatRecallService.score("进场", null, null, "table", terms), 0.001);
        assertEquals(1.8, ChatRecallService.score("进场", null, null, "preamble", terms), 0.001);
        assertEquals(1.8, ChatRecallService.score("进场", null, null, "paragraph", terms), 0.001);
        assertEquals(3.0, ChatRecallService.score("进场", null, null, "clause", terms), 0.001);
    }

    @Test
    void eachTermCountsOnce() {
        List<ChatRecallService.Term> terms = List.of(new ChatRecallService.Term("进场", 3.0));
        assertEquals(3.0, ChatRecallService.score("进场进场进场", null, null, "clause", terms), 0.001);
    }

    @Test
    void whitelistExtractionKeepsExistingWords() {
        List<ChatRecallService.Term> terms = ChatRecallService.terms("非公开协议转让是否需要重新评估");
        assertEquals(List.of("评估", "转让", "非公开协议", "重新评估"), terms.stream()
                .map(ChatRecallService.Term::text).toList());
        assertTrue(terms.stream().allMatch(t -> t.weight() == 3.0));
    }
}
