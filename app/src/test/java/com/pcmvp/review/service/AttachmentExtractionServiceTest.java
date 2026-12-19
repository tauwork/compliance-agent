package com.pcmvp.review.service;

import com.pcmvp.agent.service.FieldGuideRegistry;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.FileTypeDetector;
import com.pcmvp.policy.ingest.model.ParsedDocument;
import com.pcmvp.policy.ingest.parser.DocumentParser;
import com.pcmvp.rule.service.EntryGateService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 附件抽取：元数据驱动类型转换/枚举 unknownValue、false 不吞、缺失不补默认值、槽位进入标题与 prompt。 */
class AttachmentExtractionServiceTest {

    private final FieldGuideRegistry guide = new FieldGuideRegistry("classpath:field-guide.yml");
    private final EntryGateService gate = new EntryGateService("classpath:entry-requirements.yml");

    private AttachmentExtractionService service(DeepSeekClient llm, DocumentParser parser) {
        FileTypeDetector detector = mock(FileTypeDetector.class);
        when(detector.detect(anyString(), any())).thenReturn(FileKind.TXT);
        return new AttachmentExtractionService(List.of(parser), detector, llm, guide, gate);
    }

    private DeepSeekClient llmReturning(String json) {
        DeepSeekClient llm = mock(DeepSeekClient.class);
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(eq("lease_attachment_extract"), anyString(), anyString())).thenReturn(json);
        return llm;
    }

    @Test
    void metadataDrivenCoercionKeepsFalseAndUnknownValue() {
        String json = "{\"materials\":{},\"contents\":{},\"fields\":{"
                + "\"has_rent_free_clause\":false,"
                + "\"is_renewal\":\"否\","
                + "\"original_lease_area_sqm\":\"120.5\","
                + "\"original_lease_term_months\":36,"
                + "\"third_party_assessment_status\":\"UNKNOWN\","
                + "\"lease_trade_method\":\"SOME_UNKNOWN_VALUE\""
                + "},\"evidence\":{}}";
        AttachmentExtractionService svc = service(llmReturning(json), mock(DocumentParser.class));
        AttachmentExtractionService.Result result = svc.extractText("合同正文", null, List.of());
        assertEquals("LLM", result.source());
        assertEquals(false, result.facts().get("has_rent_free_clause"));
        assertEquals(false, result.facts().get("is_renewal"));
        assertEquals(120.5, ((Number) result.facts().get("original_lease_area_sqm")).doubleValue());
        assertEquals(36L, ((Number) result.facts().get("original_lease_term_months")).longValue());
        // UNKNOWN 归一为字段声明的 unknownValue，不被当作未抽取丢弃
        assertEquals("UNVERIFIABLE", result.facts().get("third_party_assessment_status"));
        // 未声明 unknownValue 的枚举保持历史行为：非 UNKNOWN 文本原样返回
        assertEquals("SOME_UNKNOWN_VALUE", result.facts().get("lease_trade_method"));
    }

    @Test
    void missingFieldsAreNotDefaulted() {
        String json = "{\"materials\":{},\"contents\":{},\"fields\":{\"is_renewal\":true},\"evidence\":{}}";
        AttachmentExtractionService.Result result =
                service(llmReturning(json), mock(DocumentParser.class)).extractText("合同正文", null, List.of());
        assertEquals(true, result.facts().get("is_renewal"));
        assertFalse(result.facts().containsKey("has_rent_free_clause"));
        assertFalse(result.facts().containsKey("original_lease_area_sqm"));
        assertFalse(result.facts().containsKey("third_party_assessment_status"));
    }

    @Test
    void invalidEnumValueAndUnknownWithoutDeclaration() {
        String json = "{\"materials\":{},\"contents\":{},\"fields\":{"
                + "\"third_party_assessment_status\":\"SELF_MADE\","
                + "\"lease_method\":\"UNKNOWN\","
                + "\"lease_trade_method\":\"OPEN_BIDDING\""
                + "},\"evidence\":{}}";
        AttachmentExtractionService.Result result =
                service(llmReturning(json), mock(DocumentParser.class)).extractText("合同正文", null, List.of());
        // 声明了 unknownValue 的枚举：非法值归一为 unknownValue
        assertEquals("UNVERIFIABLE", result.facts().get("third_party_assessment_status"));
        // 无 unknownValue 的枚举：历史行为，UNKNOWN 丢弃
        assertFalse(result.facts().containsKey("lease_method"));
        assertEquals("OPEN_BIDDING", result.facts().get("lease_trade_method"));
    }

    @Test
    void materialFactsMapFoundTrueAndUnknownFalse() {
        AttachmentExtractionService.Result result = new AttachmentExtractionService.Result(
                java.util.Map.of(), java.util.Map.of("租赁合同", "FOUND", "招租方案", "UNKNOWN"),
                java.util.Map.of("租赁合同｜租赁期限", "FOUND", "租赁合同｜修缮责任", "MISSING",
                        "租赁合同｜违约责任", "UNKNOWN"),
                java.util.Map.of(), "LLM", null, java.util.List.of());
        java.util.Map<String, Object> facts = AttachmentExtractionService.materialFacts(result);
        assertEquals(true, facts.get("material:租赁合同"));
        assertEquals(false, facts.get("material:招租方案"));
        assertEquals(true, facts.get("material_content:租赁合同:租赁期限"));
        assertEquals(false, facts.get("material_content:租赁合同:修缮责任"));
        assertEquals(false, facts.get("material_content:租赁合同:违约责任"));
    }

    @Test
    void slotLabelAppearsInAttachmentTitleAndPrompt() {
        DocumentParser parser = mock(DocumentParser.class);
        when(parser.supports(any())).thenReturn(true);
        when(parser.parse(any(), anyString(), anyString()))
                .thenReturn(new ParsedDocument("出租面积：100㎡", List.of(), null));
        DeepSeekClient llm = llmReturning("{\"materials\":{},\"contents\":{},\"fields\":{},\"evidence\":{}}");
        AttachmentExtractionService svc = service(llm, parser);
        AttachmentExtractionService.Source source = new AttachmentExtractionService.Source(
                "prev.pdf", "x".getBytes(StandardCharsets.UTF_8), "prev_contract");
        svc.extract(List.of(source), List.of());
        ArgumentCaptor<String> userPrompt = ArgumentCaptor.forClass(String.class);
        verify(llm).chat(eq("lease_attachment_extract"), anyString(), userPrompt.capture());
        assertTrue(userPrompt.getValue().contains("===== [上一次租赁合同] prev.pdf ====="));
        assertTrue(userPrompt.getValue().contains("附件标题会标注材料槽位"));
        assertTrue(userPrompt.getValue().contains("不得省略"));
    }
}
