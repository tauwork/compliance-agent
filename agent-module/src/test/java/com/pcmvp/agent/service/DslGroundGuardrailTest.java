package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * BUG-18 回归：转租护栏改为字段接地配置（dslGroundRules），拦截条件与文案
 * 不再写死文档16措辞/条号；行为条款误用 sublease_clause 照旧拦截且理由通用。
 */
class DslGroundGuardrailTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    /** p18 二、（四）3 合同变更转租：转租行为条款，没有约定/明确类用语。 */
    private static final String P18_CLAUSE =
            "合同变更：承租人原则上不得将物业转租、分租，确需转租、分租的，必须征得公司同意。";

    @Test
    void p18BehaviorClauseRejectsSubleaseClauseFieldWithGenericReason() throws Exception {
        String dsl = "[{\"field\":\"sublease_occurred\",\"op\":\"eq\",\"value\":true},"
                + "{\"field\":\"sublease_clause\",\"op\":\"eq\",\"value\":false},"
                + "{\"field\":\"sublease_support\",\"op\":\"neq\",\"value\":\"COMPLETE\"},"
                + "{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"物业\"}]";
        String reason = reject(P18_CLAUSE, "转租未征得公司同意", dsl);
        assertEquals("sublease_clause 判定的是合同是否约定转租事项；所引条款是转租行为要求，"
                + "应改用 sublease_occurred 并补充同意/审批条件", reason);
        assertFalse(reason.contains("第十二条"), "理由文案不得带文档16条号");
        assertFalse(reason.contains("第二十一条"), "理由文案不得带文档16条号");
    }

    @Test
    void behaviorRuleWithoutSubleaseClausePasses() throws Exception {
        String dsl = "[{\"field\":\"sublease_occurred\",\"op\":\"eq\",\"value\":true}]";
        assertNull(reject(P18_CLAUSE, "转租未征得公司同意", dsl), "未用 sublease_clause，护栏不得触发");
    }

    @Test
    void clauseDeclaringAgreementPasses() throws Exception {
        String clause = "租赁合同应当约定物业转租事项；约定不得转租的，承租人不得转租、分租。";
        String dsl = "[{\"field\":\"sublease_clause\",\"op\":\"eq\",\"value\":false},"
                + "{\"field\":\"sublease_support\",\"op\":\"neq\",\"value\":\"COMPLETE\"},"
                + "{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\",\"content\":\"转租事项\"}]";
        assertNull(reject(clause, "合同未约定不得转租仍转租", dsl), "条款声明了约定类要求且已联动例外与材料，应放行");
    }

    @Test
    void agreementWordWithoutTopicStillRejects() throws Exception {
        String clause = "租金应当在合同中明确并按约定支付。";
        String dsl = "[{\"field\":\"sublease_clause\",\"op\":\"eq\",\"value\":false},"
                + "{\"field\":\"sublease_support\",\"op\":\"neq\",\"value\":\"COMPLETE\"},"
                + "{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"合同\",\"content\":\"约定支付\"}]";
        assertEquals("sublease_clause 判定的是合同是否约定转租事项；所引条款是转租行为要求，"
                + "应改用 sublease_occurred 并补充同意/审批条件", reject(clause, "转租未征得同意", dsl));
    }

    @Test
    void subleaseClauseTrueStillRejected() throws Exception {
        String clause = "租赁合同应当约定物业转租事项；约定不得转租的，承租人不得转租、分租。";
        String dsl = "[{\"field\":\"sublease_clause\",\"op\":\"eq\",\"value\":true}]";
        assertEquals("sublease_clause=true 表示合同已约定不得转租，不是违规；违规应为 false",
                reject(clause, "转租未征得同意", dsl));
    }

    private String reject(String clauseText, String ruleName, String dsl) throws Exception {
        Clause clause = new Clause();
        clause.setContent(clauseText);
        return service.dslRejectReason(om.readTree(dsl), "lease", ruleName, clause);
    }
}
