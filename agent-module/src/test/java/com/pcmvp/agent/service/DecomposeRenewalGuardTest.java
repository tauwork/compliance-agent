package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 拆解侧：checkHint 解析与 DSL 护栏对新字段的兼容性（不绑定政策/条款号）。
 * 字段/取值夹具取自条款文本与字段指南，规则形态覆盖适用范围前置、字段比较、核验状态拆红黄。
 */
class DecomposeRenewalGuardTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    private static Clause clause(String text) {
        Clause c = new Clause();
        c.setContent(text);
        return c;
    }

    @Test
    void parseCheckHintTrimsAndLimitsLength() throws Exception {
        JsonNode n = om.readTree("{\"checkHint\":\"  请审核员人工审核报告资质  \"}");
        assertEquals("请审核员人工审核报告资质", DecomposeService.parseCheckHint(n));
        assertNull(DecomposeService.parseCheckHint(om.readTree("{}")));
        assertNull(DecomposeService.parseCheckHint(om.readTree("{\"checkHint\":\"  \"}")));
        String longHint = "核".repeat(260);
        assertEquals(200, DecomposeService.parseCheckHint(om.readTree("{\"checkHint\":\"" + longHint + "\"}")).length());
    }

    @Test
    void renewalRuleShapesPassGuardsWithClauseFixture() throws Exception {
        Clause c = clause("公司与承租人签订续租合同应当满足以下条件：（一）续租面积不得超过原租赁合同约定的出租面积；"
                + "（二）不得约定免租期，且续租期限不得超过原出租期限；"
                + "（三）续租价格应当经具有房地产评估资质的第三方机构评估确定。");
        String[][] cases = {
                {"续租面积超过原租赁合同约定出租面积",
                        "[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                                + "{\"field\":\"original_lease_area_sqm\",\"op\":\"lt_field\",\"value\":\"lease_area_sqm\"}]"},
                {"续租合同约定免租期",
                        "[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                                + "{\"field\":\"has_rent_free_clause\",\"op\":\"eq\",\"value\":true}]"},
                {"续租期限超过原出租期限",
                        "[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                                + "{\"field\":\"original_lease_term_months\",\"op\":\"lt_field\",\"value\":\"lease_term_months\"}]"},
                {"续租未提供评估报告或评估报告不合格",
                        "[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                                + "{\"field\":\"third_party_assessment_status\",\"op\":\"in\","
                                + "\"value\":[\"NOT_PROVIDED\",\"UNQUALIFIED\"]}]"},
                {"续租评估报告是否合格无法核实，需人工核查",
                        "[{\"field\":\"is_renewal\",\"op\":\"eq\",\"value\":true},"
                                + "{\"field\":\"third_party_assessment_status\",\"op\":\"eq\",\"value\":\"UNVERIFIABLE\"}]"}
        };
        for (String[] tc : cases) {
            assertNull(service.dslRejectReason(om.readTree(tc[1]), "lease", tc[0], c),
                    "规则形状不应被误拦截：" + tc[0]);
        }
    }

    @Test
    void substantiveConditionCannotBeExpressedWithStated() throws Exception {
        Clause c = clause("公司与承租人签订续租合同应当满足以下条件：（三）续租价格应当经具有房地产评估资质的第三方机构评估确定。");
        String dsl = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"续租合同\","
                + "\"content\":\"续租价格应当经具有房地产评估资质的第三方机构评估确定\"}]";
        String reject = service.dslRejectReason(om.readTree(dsl), "lease", null, c);
        assertNotNull(reject);
        assertTrue(reject.contains("实质条件") || reject.contains("逐字"));
    }

    @Test
    void contentRequirementStillAllowedForStated() throws Exception {
        Clause c = clause("租赁合同应当载明租赁期限、租金及支付方式。");
        String dsl = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\","
                + "\"content\":\"租赁期限、租金及支付方式\"}]";
        assertNull(service.dslRejectReason(om.readTree(dsl), "lease", null, c));
    }
}
