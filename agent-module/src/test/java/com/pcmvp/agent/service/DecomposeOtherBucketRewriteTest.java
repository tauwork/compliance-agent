package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import com.pcmvp.rule.domain.Rule;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OTHER 桶自动改写回归（2026-12-14 定案）：模型无视指令生成 property_use in ["OTHER"]，
 * 护栏拦截后按「其他类档 = 同条款列举档的补集」确定性改写为 not_in，无人工介入；
 * 无兄弟档时维持拒绝（fail-closed）。
 */
class DecomposeOtherBucketRewriteTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    private static final String OTHER_BUCKET =
            "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                    + "{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"OTHER\"]}]";
    private static final String LISTED_TIER =
            "[{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\",\"RESIDENTIAL\"]},"
                    + "{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";

    @Test
    void otherBucketDetectedInScalarAndArray() throws Exception {
        assertTrue(DecomposeService.isOtherBucketUse(om.readTree(OTHER_BUCKET)));
        assertTrue(DecomposeService.isOtherBucketUse(om.readTree(
                "[{\"field\":\"property_use\",\"op\":\"eq\",\"value\":\"OTHER\"}]")));
        assertFalse(DecomposeService.isOtherBucketUse(om.readTree(LISTED_TIER)));
        assertFalse(DecomposeService.isOtherBucketUse(om.readTree(
                "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000}]")));
    }

    @Test
    void siblingListFoundFromListedTierDraft() throws Exception {
        Rule sibling = new Rule();
        sibling.setClauseId(10L);
        sibling.setDsl(LISTED_TIER);
        assertEquals(List.of("COMMERCIAL", "RESIDENTIAL"),
                service.siblingUseList(List.of(sibling), 10L));
    }

    @Test
    void siblingListIgnoresOtherBucketAndOtherClauses() throws Exception {
        Rule otherBucketSibling = new Rule();
        otherBucketSibling.setClauseId(10L);
        otherBucketSibling.setDsl(OTHER_BUCKET);
        Rule otherClause = new Rule();
        otherClause.setClauseId(11L);
        otherClause.setDsl(LISTED_TIER);
        assertNull(service.siblingUseList(List.of(otherBucketSibling), 10L));
        assertNull(service.siblingUseList(List.of(otherClause), 10L));
        assertNull(service.siblingUseList(List.of(), 10L));
    }

    @Test
    void rewriteReplacesUseConditionWithComplement() throws Exception {
        JsonNode rewritten = service.rewriteToNotIn(om.readTree(OTHER_BUCKET),
                List.of("COMMERCIAL", "RESIDENTIAL"));
        assertTrue(rewritten.isArray());
        assertEquals(2, rewritten.size());
        boolean hasNotIn = false;
        for (JsonNode c : rewritten) {
            if ("property_use".equals(c.path("field").asText())) {
                assertEquals("not_in", c.path("op").asText());
                assertEquals("[\"COMMERCIAL\",\"RESIDENTIAL\"]", c.path("value").toString());
                hasNotIn = true;
            } else {
                assertEquals("lease_area_sqm", c.path("field").asText());
            }
        }
        assertTrue(hasNotIn);
    }

    @Test
    void rewrittenComplementPassesAllGuardrails() throws Exception {
        JsonNode rewritten = service.rewriteToNotIn(om.readTree(OTHER_BUCKET),
                List.of("COMMERCIAL", "RESIDENTIAL"));
        Clause clause = new Clause();
        clause.setContent("工业交通仓储类、其他类用途的财产，单宗或者一次性招租面积在5000平方米以上的。");
        assertNull(service.dslRejectReason(rewritten, "lease", "其他类用途大面积财产未公开招租", clause),
                "补集形状应通过全部护栏");
    }
}
