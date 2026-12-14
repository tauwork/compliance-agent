package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * OTHER 桶护栏回归：property_use 的 OTHER 取值（标量 eq 与数组 in）不得进档位判断——
 * 「其他类」是开放集合，其余档必须用 not_in 排除已列举类别；事实侧无 OTHER 映射前提。
 * 2026-12-14 重拆实证：模型无视 guide 指令仍生成 in ["OTHER"]，靠此护栏硬拦。
 */
class DslNameGuardrailTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    private String reject(String dsl) throws Exception {
        Clause clause = new Clause();
        clause.setContent("工业交通仓储类、其他类用途的财产，单宗或者一次性招租面积在5000平方米以上的。");
        return service.dslRejectReason(om.readTree(dsl), "lease", "大面积财产未公开招租", clause);
    }

    @Test
    void scalarOtherRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                + "{\"field\":\"property_use\",\"op\":\"eq\",\"value\":\"OTHER\"}]";
        assertEquals("其他类是开放集合，其余档请用 not_in 排除已列举类别，OTHER 不得作为档位判断取值（事实侧无 OTHER 映射前提）",
                reject(dsl));
    }

    @Test
    void inOtherRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                + "{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"OTHER\"]}]";
        assertEquals("其他类是开放集合，其余档请用 not_in 排除已列举类别，OTHER 不得作为档位判断取值（事实侧无 OTHER 映射前提）",
                reject(dsl));
    }

    @Test
    void notInExcludingListedCategoriesPasses() throws Exception {
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":5000},"
                + "{\"field\":\"property_use\",\"op\":\"not_in\",\"value\":[\"COMMERCIAL\",\"RESIDENTIAL\"]}]";
        assertNull(reject(dsl), "补集式表达是定案形状，放行");
    }
}
