package com.pcmvp.policy.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkTokenizerTest {

    private final ChunkTokenizer tokenizer = new ChunkTokenizer();

    @Test
    void buildsNonEmptySearchTextAndDropsPunctuation() {
        String text = tokenizer.buildSearchText("第八条 进场交易",
                "第八条", "资产处置应当进入产权交易机构公开挂牌，金额门槛为 100000 元。");
        assertFalse(text.isBlank());
        assertTrue(text.contains("进场"));
        assertTrue(text.contains("产权"));
        assertFalse(text.contains("，"));
        assertFalse(text.contains("。"));
    }

    @Test
    void queryTermsKeepLegalWords() {
        List<String> terms = tokenizer.queryTerms("资产处置免于进场交易的条件是什么");
        assertTrue(terms.contains("进场"));
        assertTrue(terms.contains("交易"));
    }

    @Test
    void emptyInputReturnsEmpty() {
        assertTrue(tokenizer.queryTerms("").isEmpty());
        assertTrue(tokenizer.buildSearchText(null, null, null).isEmpty());
    }
}
