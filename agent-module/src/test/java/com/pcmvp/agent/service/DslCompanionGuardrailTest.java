package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * BUG-17 回归：伴随要求护栏按条款原文接地，不再跨政策误杀。
 * 文档16 第26条（声明了市政府批准/特殊情况）照旧拦截；其它政策（如 p18）放行。
 */
class DslCompanionGuardrailTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    /** p18 二、租赁方案：只声明了"不超10年"，没有市政府批准要求。 */
    private static final String P18_CLAUSE = "对外租赁物业必须制定物业租赁方案。物业租赁方案应包括："
            + "租赁基本情况（包括权属、用途、业态和抵押等情况）、可行性、租赁期限（不超10年）、"
            + "承租条件、租金收缴方式、租金（参考第三方评估报告）拟定依据等。";

    /** 文档16 第26条：声明了特殊情况、10年上限和市政府批准。 */
    private static final String DOC16_CLAUSE = "政府物业租赁期限一般不得超过5年，特殊情况不超过10年，"
            + "经市政府批准的重大事项可适当延长租期，但不得违反《中华人民共和国合同法》的规定。";

    @Test
    void p18TermRulePassesWithoutCityApprovalGrounding() throws Exception {
        String dsl = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]";
        assertNull(reject(P18_CLAUSE, "租期超过10年", dsl), "条款没声明市政府批准要求，不得拦截");
    }

    @Test
    void doc16TermRuleStillRequiresCityApproval() throws Exception {
        String dsl = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]";
        assertEquals("超过10年需要市政府批准条件", reject(DOC16_CLAUSE, "租期超过10年", dsl));
    }

    @Test
    void doc16FiveYearRuleStillRequiresSpecialCase() throws Exception {
        String dsl = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60}]";
        assertEquals("超过5年需要特殊情况说明条件", reject(DOC16_CLAUSE, "租期超过5年", dsl));
    }

    @Test
    void groundedFiveYearRuleNeedsTenYearCap() throws Exception {
        String dsl = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60},"
                + "{\"field\":\"special_case_note\",\"op\":\"eq\",\"value\":\"经市政府批准的重大事项\"}]";
        assertEquals("5年规则需限定不超过10年，避免与10年规则重叠", reject(DOC16_CLAUSE, "租期超过5年", dsl));
    }

    @Test
    void ungroundedFiveYearRulePasses() throws Exception {
        String clause = "租期超过5年的，应当在合同中约定每年调整租金。";
        String dsl = "[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60}]";
        assertNull(reject(clause, "租期超过5年", dsl), "条款没声明特殊情况要求，不得拦截");
    }

    private String reject(String clauseText, String ruleName, String dsl) throws Exception {
        Clause clause = new Clause();
        clause.setContent(clauseText);
        return service.dslRejectReason(om.readTree(dsl), "lease", ruleName, clause);
    }
}
