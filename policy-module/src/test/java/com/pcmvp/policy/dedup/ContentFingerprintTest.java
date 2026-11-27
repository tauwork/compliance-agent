package com.pcmvp.policy.dedup;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentFingerprintTest {

    @Test
    void whitespaceAndWidthDoNotChangeFingerprint() {
        String a = "第一条 为规范管理，制定本办法。\n第二条 本办法适用于中央企业。";
        String b = "第一条　为规范管理, 制定本办法.\r\n\r\n第二条　本办法适用于中央企业.";
        assertEquals(ContentFingerprint.normalize(a), ContentFingerprint.normalize(b));
        assertEquals(ContentFingerprint.sha256(ContentFingerprint.normalize(a)),
                ContentFingerprint.sha256(ContentFingerprint.normalize(b)));
    }

    @Test
    void semanticPunctuationIsKept() {
        // 不能把小数点删掉，否则 3.5% 与 35% 会被当成同一段正文
        assertNotEquals(ContentFingerprint.normalize("赔偿 3.5%"), ContentFingerprint.normalize("赔偿 35%"));
    }

    @Test
    void oneCharacterEditStaysHighlySimilar() {
        String base = "第一条 为规范中央企业违规经营投资责任追究工作，进一步完善国有资产监督管理制度，"
                + "落实国有资产保值增值责任，防止国有资产流失，促进企业依法合规经营，"
                + "服务做强做优做大国有企业和国有资本，根据有关法律法规制定本办法。\n"
                + "第二条 本办法所称中央企业，是指国务院国有资产监督管理委员会代表国务院履行出资人职责的国家出资企业。";
        String edited = base.replace("进一步完善", "进一步健全");
        assertNotEquals(ContentFingerprint.sha256(ContentFingerprint.normalize(base)),
                ContentFingerprint.sha256(ContentFingerprint.normalize(edited)));

        double score = ContentFingerprint.similarity(
                ContentFingerprint.simhash(ContentFingerprint.normalize(base)),
                ContentFingerprint.simhash(ContentFingerprint.normalize(edited)));
        assertTrue(score >= 0.90, "one-character edit similarity too low: " + score);
    }

    @Test
    void differentDocumentsAreNotSimilar() {
        String a = "第一条 为规范中央企业违规经营投资责任追究工作，进一步完善国有资产监督管理制度，"
                + "落实国有资产保值增值责任，防止国有资产流失，促进企业依法合规经营。";
        String b = "第一条 为加强安全生产管理，防止和减少生产安全事故，保障人民群众生命和财产安全，"
                + "促进经济社会持续健康发展，根据安全生产法制定本条例。";
        double score = ContentFingerprint.similarity(
                ContentFingerprint.simhash(ContentFingerprint.normalize(a)),
                ContentFingerprint.simhash(ContentFingerprint.normalize(b)));
        assertTrue(score < 0.90, "different documents should not trigger L2: " + score);
    }

    @Test
    void emptyTextIsEmptyFingerprint() {
        assertEquals("", ContentFingerprint.normalize(null));
        assertEquals("", ContentFingerprint.normalize("  \n\t　"));
        assertEquals(0L, ContentFingerprint.simhash(""));
    }
}
