package com.pcmvp.review.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 租赁交易方式维度文本抽取：A 维度（是否公开招租）与 B 维度（交易方式）独立抽取。 */
class LeaseMethodTextParserTest {

    @Test
    void labelWithOpenBidding() {
        assertEquals("OPEN_BIDDING", LeaseMethodTextParser.extractTradeMethod("交易方式：公开招标"));
    }

    @Test
    void actionPhraseSingleSourceWithoutLabel() {
        assertEquals("SINGLE_SOURCE_NEGOTIATION",
                LeaseMethodTextParser.extractTradeMethod("公司通过公共资源交易平台直接采用单一来源谈判方式进行："));
    }

    @Test
    void actionPhraseAuction() {
        assertEquals("AUCTION", LeaseMethodTextParser.extractTradeMethod("采用竞价方式确定承租人"));
    }

    @Test
    void actionPhraseCompetitiveNegotiation() {
        assertEquals("COMPETITIVE_NEGOTIATION", LeaseMethodTextParser.extractTradeMethod("拟采用竞争性谈判方式"));
    }

    @Test
    void actionPhraseDirectAgreement() {
        assertEquals("DIRECT_AGREEMENT", LeaseMethodTextParser.extractTradeMethod("确定采用直接协议方式"));
        assertEquals("DIRECT_AGREEMENT", LeaseMethodTextParser.extractTradeMethod("协议出租"));
    }

    @Test
    void labelWithOtherLegalMethod() {
        assertEquals("OTHER", LeaseMethodTextParser.extractTradeMethod("招租方案明确：交易方式为其他法定方式"));
    }

    @Test
    void multipleOptionalMethodsWithoutDecisionIsNull() {
        assertNull(LeaseMethodTextParser.extractTradeMethod("可采用公开招标、竞价、竞争性谈判方式"));
    }

    @Test
    void articleFourteenClauseIsNotFact() {
        assertNull(LeaseMethodTextParser.extractTradeMethod(
                "产生3个以上符合条件的意向承租人的，可以采用公开招标、竞价或者竞争性谈判方式"));
    }

    @Test
    void legalCitationWithoutCurrentDecisionIsNull() {
        assertNull(LeaseMethodTextParser.extractTradeMethod(
                "根据《实施细则》第十四条，可以采用单一来源谈判方式"));
    }

    @Test
    void leaseMethodAndTradeMethodAreIndependent() {
        String text = "本次招租采用公开招租方式，交易方式为公开招标";
        assertEquals("PUBLIC", LeaseMethodTextParser.extractLeaseMethod(text));
        assertEquals("OPEN_BIDDING", LeaseMethodTextParser.extractTradeMethod(text));
    }

    @Test
    void bareSingleWordAcceptedButTwoWordsIsNull() {
        assertEquals("SINGLE_SOURCE_NEGOTIATION", LeaseMethodTextParser.extractTradeMethod("单一来源谈判"));
        assertNull(LeaseMethodTextParser.extractTradeMethod("单一来源谈判和公开招标"));
    }
}
