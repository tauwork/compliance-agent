package com.pcmvp.policy.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddingSplitterTest {

    @Test
    void targetIsDerivedFromMaxTokens() {
        assertEquals(384, EmbeddingSplitter.targetChars(512));
        assertEquals(6144, EmbeddingSplitter.targetChars(8192));
        assertEquals(64, EmbeddingSplitter.targetChars(1));
        assertEquals("v1:512", EmbeddingSplitter.splitterVersion(512));
    }

    @Test
    void longContentIsSplitIntoContiguousParts() {
        String content = "第一条 为规范资产处置行为，制定本办法。".repeat(240); // ~4800 字
        List<EmbeddingSplitter.Part> parts = EmbeddingSplitter.split(content, "资产处置办法", 512);
        assertTrue(parts.size() > 1);
        int target = EmbeddingSplitter.targetChars(512);
        for (int i = 0; i < parts.size(); i++) {
            EmbeddingSplitter.Part p = parts.get(i);
            assertEquals(i + 1, p.partNo());
            // 允许 heading 前缀带来的少量超出；正文本身不超过目标
            assertTrue(p.text().length() <= target + 100, "part too long: " + p.text().length());
            assertTrue(p.text().startsWith("资产处置办法\n"));
        }
    }

    @Test
    void headingIsNotDuplicatedWhenEqualsContent() {
        String content = "第八条 资产处置应当进场交易。";
        List<EmbeddingSplitter.Part> parts = EmbeddingSplitter.split(content, content, 512);
        assertEquals(1, parts.size());
        assertEquals(content, parts.get(0).text());
    }

    @Test
    void headingAlreadyPrefixedInContentIsNotDuplicated() {
        String content = "第八条（进场交易）企业转让重大资产，账面价值达到80万元的，应当进场。";
        List<EmbeddingSplitter.Part> parts = EmbeddingSplitter.split(content, "第八条（进场交易）", 512);
        assertEquals(1, parts.size());
        assertEquals(content, parts.get(0).text());
    }

    @Test
    void keepsClauseNumbersAndPlainNumbersReadable() {
        String content = ("前文。" + "第十二条 应当以评估价为基础确定挂牌价，金额 100000 元，比例 50%。").repeat(40);
        List<EmbeddingSplitter.Part> parts = EmbeddingSplitter.split(content, null, 128);
        assertTrue(parts.size() > 1);
        for (EmbeddingSplitter.Part p : parts) {
            // 每个 part 都应包含完整正文，不应只剩一个“第”或被截断的数字尾巴
            assertTrue(p.text().length() > 20);
            assertTrue(!p.text().endsWith("第"));
        }
    }
}
