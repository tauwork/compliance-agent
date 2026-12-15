package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台谓词归位 + entity_type 使用形状护栏（字段维度定案 2026-12-14/12-15 的机制落地）：
 * platform_type=SZ_PUBLIC 确定性改写为 lease_method=PUBLIC；其余 platform_type 形态、
 * 非特殊主体审批形状的 entity_type 一律拦截落 gap（fail-closed）。模型零参与、不绑政策或条款号。
 */
class PlatformPredicateNormalizeTest {

    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    private final ObjectMapper om = new ObjectMapper();

    /** 条款文本避开 definitionPhrases（本办法所称/是指等），且不含任何阈值/材料/主题接地词。 */
    private final Clause clause = clause("集体企业出租财产应当编制招租方案并按规定备案。");

    @Test
    void platformEqSzPublicRewrittenToLeaseMethodPublic() {
        JsonNode dsl = service.normalizePlatformPredicates(dsl(
                "[{\"field\":\"platform_type\",\"op\":\"eq\",\"value\":\"SZ_PUBLIC\"},"
                        + "{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"招租方案\"}]"));
        assertEquals("lease_method", dsl.get(0).path("field").asText());
        assertEquals("PUBLIC", dsl.get(0).path("value").asText());
        assertEquals("招租方案", dsl.get(1).path("value").asText());
    }

    @Test
    void rewrittenDslPassesGuardrails() {
        JsonNode dsl = service.normalizePlatformPredicates(dsl(
                "[{\"field\":\"platform_type\",\"op\":\"eq\",\"value\":\"SZ_PUBLIC\"},"
                        + "{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"招租方案\"}]"));
        assertNull(service.dslRejectReason(dsl, "lease", "未编制招租方案", clause));
    }

    @Test
    void otherPlatformShapesRejected() {
        for (String raw : new String[]{
                "[{\"field\":\"platform_type\",\"op\":\"neq\",\"value\":\"SZ_PUBLIC\"}]",
                "[{\"field\":\"platform_type\",\"op\":\"eq\",\"value\":\"THIRD_PARTY\"}]",
                "[{\"field\":\"platform_type\",\"op\":\"eq\",\"value\":\"NONE\"}]"}) {
            String reason = service.dslRejectReason(dsl(raw), "lease", "未在平台发布招租公告", clause);
            assertTrue(reason != null && reason.contains("platform_type"), raw);
        }
    }

    @Test
    void entityTypeWithoutApprovalFieldRejected() {
        String reason = service.dslRejectReason(dsl(
                "[{\"field\":\"entity_type\",\"op\":\"eq\",\"value\":\"INST_ENTERPRISE\"},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"}]"),
                "lease", "集体企业未编制招租方案", clause);
        assertTrue(reason != null && reason.contains("entity_type"), String.valueOf(reason));
    }

    @Test
    void publicScopedRuleNeedsNoNonpublicLawfulnessGate() {
        // 规则名含「公开招租」但 lease_method=PUBLIC 只是场景前置（如第七条编方案义务），
        // 非公开合法性闸门只约束未公开方向（forbidValues: [NON_PUBLIC]），不应拦截本形状。
        assertNull(service.dslRejectReason(dsl(
                "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"},"
                        + "{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"招租方案\"}]"),
                "lease", "公开招租未编制招租方案", clause));
    }

    @Test
    void nonPublicDirectionStillRequiresLawfulnessGate() {
        String reason = service.dslRejectReason(dsl(
                "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]"),
                "lease", "应公开招租而未公开招租", clause);
        assertTrue(reason != null && reason.contains("nonpublic_lawfulness"), String.valueOf(reason));
    }

    @Test
    void entityTypeWithApprovalFieldAllowed() {
        assertNull(service.dslRejectReason(dsl(
                "[{\"field\":\"entity_type\",\"op\":\"eq\",\"value\":\"UNHOOKED\"},"
                        + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},"
                        + "{\"field\":\"investor_approval_no\",\"op\":\"eq\",\"value\":\"\"}]"),
                "lease", "特殊主体未报审批", clause));
    }

    @Test
    void dslWithoutPlatformOrEntityUntouched() {
        JsonNode dsl = dsl("[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},"
                + "{\"field\":\"nonpublic_lawfulness\",\"op\":\"eq\",\"value\":\"UNLAWFUL\"}]");
        assertEquals(dsl, service.normalizePlatformPredicates(dsl));
        assertNull(service.dslRejectReason(dsl, "lease", "非公开招租", clause));
    }

    @Test
    void rewriteCollapsesDuplicateLeaseMethodCondition() {
        JsonNode dsl = service.normalizeDraftDsl(dsl(
                "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"},"
                        + "{\"field\":\"platform_type\",\"op\":\"eq\",\"value\":\"SZ_PUBLIC\"}]"), "lease");
        assertEquals(1, dsl.size());
        assertEquals("lease_method", dsl.get(0).path("field").asText());
        assertEquals("PUBLIC", dsl.get(0).path("value").asText());
    }

    private JsonNode dsl(String json) {
        try {
            return om.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Clause clause(String content) {
        Clause c = new Clause();
        c.setContent(content);
        return c;
    }
}
