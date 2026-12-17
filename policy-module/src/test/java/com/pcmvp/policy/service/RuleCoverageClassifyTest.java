package com.pcmvp.policy.service;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.service.RuleCoverageService.GapInfo;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 未生成归因的原文模式识别：引用其他条款、跨文档基线比较、禁止性内容、缺字段。
 * 只依赖原文用语模式，不依赖数据库。
 */
class RuleCoverageClassifyTest {

    private final SemanticLexiconRegistry registry =
            new SemanticLexiconRegistry("classpath:semantic-roles.yml");
    private final ClauseReferenceResolver resolver = new ClauseReferenceResolver(registry);
    private final RuleCoverageService service = new RuleCoverageService(null, null, registry, resolver);

    private static Clause clause(String no, String content) {
        Clause c = new Clause();
        c.setClauseNo(no);
        c.setContent(content);
        return c;
    }

    @Test
    void classifiesReferenceToOtherArticle() {
        GapInfo gap = service.classifyByText("续租价格应当按照本指引第八条规定的方式确定。");
        assertEquals("missing_reference", gap.reasonCode());
        assertTrue(gap.detail().contains("第八条"));
    }

    @Test
    void resolvedReferenceIsNotDeadEnd() {
        GapInfo gap = service.classifyByText("租赁合同应当按照本指引第二十二条进行报送、存档。",
                List.of(clause("第二十二条", "租赁合同应当报送街道监管机构并存档。")));
        assertNull(gap, "引用可解析时不再归 missing_reference，原文也没有其他模式，交给调用方按 manual 处理");
    }

    @Test
    void resolvedReferenceFallsThroughToBaselinePattern() {
        GapInfo gap = service.classifyByText("按照本指引第八条执行时，不得超出原租赁合同约定的出租面积。",
                List.of(clause("第八条", "执行方式。")));
        assertEquals("cross_document_compare", gap.reasonCode(),
                "引用解析成功后按剩余的真实模式归因");
    }

    @Test
    void danglingReferenceKeepsMissingReferenceAndNamesTarget() {
        GapInfo gap = service.classifyByText("不属于本指引第十六条规定情形的，不得直接采用单一来源谈判。",
                List.of(clause("第八条", "其他条款。")));
        assertEquals("missing_reference", gap.reasonCode());
        assertTrue(gap.detail().contains("第十六条"), "悬空引用应点名缺失的目标条号");
    }

    @Test
    void classifiesCrossDocumentAreaBaseline() {
        GapInfo gap = service.classifyByText("不得超出原租赁合同约定的出租面积；");
        assertEquals("cross_document_compare", gap.reasonCode());
        assertTrue(gap.missingFields().contains("original_lease_area_sqm"));
    }

    @Test
    void classifiesCrossDocumentTermBaselineAndFreeRent() {
        GapInfo gap = service.classifyByText("不得约定免租期，且续租期限不得超过原出租期限；");
        assertEquals("cross_document_compare", gap.reasonCode());
        assertTrue(gap.detail().contains("原出租期限"), "归因里应点名基线用语");
        assertTrue(gap.missingFields().contains("original_lease_term_months"));
        assertTrue(gap.missingFields().contains("has_rent_free_clause"), "免租期半句也要给出字段建议");
    }

    @Test
    void classifiesForbiddenFreeRentOnly() {
        GapInfo gap = service.classifyByText("合同不得约定免租期。");
        assertEquals("forbidden_content", gap.reasonCode());
        assertTrue(gap.missingFields().contains("has_rent_free_clause"));
    }

    @Test
    void fallsBackToFieldHints() {
        GapInfo gap = service.classifyByText("租赁履约保证金不得低于两个月租金。");
        assertEquals("missing_field", gap.reasonCode());
        assertTrue(gap.missingFields().contains("deposit_amount"));
    }

    @Test
    void returnsNullWhenNoPatternMatches() {
        assertNull(service.classifyByText("合同应当由双方签字盖章。"));
        assertNull(service.classifyByText(null));
        assertNull(service.classifyByText("   "));
    }

    @Test
    void manualDetailCitesDocumentMetaSignal() {
        String detail = service.manualDetail("本指导意见自印发之日起施行。");
        assertTrue(detail.contains("施行"), "理由应引用命中的公文信号词: " + detail);
        assertFalse(detail.contains("未生成可判定规则，需人工核查"), "内容可解释时不应退回固定模板句");
    }

    @Test
    void manualDetailQuotesOriginalTextWithoutModality() {
        String detail = service.manualDetail("具体表格样式见文末所附的填写说明供经办人对照。");
        assertTrue(detail.contains("具体表格样式"), "理由应引用原文开头: " + detail);
    }

    @Test
    void recordedGapReasonDecidesDispositionWithoutRole() {
        assertEquals("NOT_APPLICABLE", RuleCoverageService.dispositionForReason("permission_not_covered"));
        assertEquals("MANUAL", RuleCoverageService.dispositionForReason("open_list"));
        assertEquals("MANUAL", RuleCoverageService.dispositionForReason("missing_fact"));
        assertEquals("CHECKLIST", RuleCoverageService.dispositionForReason("procedure"));
    }

    @Test
    void manualDetailKeepsTemplateOnlyForBlankText() {
        assertEquals("未生成可判定规则，需人工核查", service.manualDetail("   "));
    }
}
