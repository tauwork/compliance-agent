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

    /** 公告发布渠道护栏：公告类条款不得用 lease_method 表达（渠道≠招租方式，歧义不生成）。 */
    private static final String NOTICE_CLAUSE =
            "集体企业应当按照经备案的招租方案编制招租公告。招租公告应当通过公共资源交易平台发布，"
                    + "同时可以增加其他途径发布，扩大征集范围。公告时间不少于5个工作日。";

    private String rejectOnClause(String clauseText, String ruleName, String dsl) throws Exception {
        Clause clause = new Clause();
        clause.setContent(clauseText);
        return service.dslRejectReason(om.readTree(dsl), "lease", ruleName, clause);
    }

    @Test
    void noticeChannelClauseRejectsLeaseMethod() throws Exception {
        String dsl = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]";
        assertEquals("lease_method 承载招租方式（公开/非公开）；公告发布渠道类条款未声明招租方式语义，"
                + "用招租方式判定公告发布属歧义，不生成规则，转人工核查",
                rejectOnClause(NOTICE_CLAUSE, "招租公告未通过公共资源交易平台发布", dsl));
    }

    @Test
    void noticeChannelClauseRejectsPublicShapeToo() throws Exception {
        String dsl = "[{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"PUBLIC\"}]";
        assertEquals("lease_method 承载招租方式（公开/非公开）；公告发布渠道类条款未声明招租方式语义，"
                + "用招租方式判定公告发布属歧义，不生成规则，转人工核查",
                rejectOnClause(NOTICE_CLAUSE, "招租公告未通过公共资源交易平台发布", dsl));
    }

    @Test
    void noticeClauseOtherFieldsPass() throws Exception {
        String dsl = "[{\"field\":\"public_notice_days\",\"op\":\"lt\",\"value\":5}]";
        assertNull(rejectOnClause(NOTICE_CLAUSE, "招租公告发布时间不足5个工作日", dsl),
                "公告条款用公示天数等本义字段表达，不受该护栏影响");
    }

    private static final String METHOD_CLAUSE =
            "符合条件的意向承租人有2个以上的，应当公开招租；只有1个的可以采用单一来源谈判方式。";

    @Test
    void singleSourceEqWithoutLawfulnessRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"SINGLE_SOURCE_NEGOTIATION\"}]";
        assertEquals("单一来源谈判命中规则必须同时判断其合法例外（single_source_lawfulness），否则会把法定适用情形误报为违规",
                rejectOnClause(METHOD_CLAUSE, "采用单一来源谈判违规", dsl));
    }

    @Test
    void singleSourceInWithoutLawfulnessRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_trade_method\",\"op\":\"in\",\"value\":[\"SINGLE_SOURCE_NEGOTIATION\"]}]";
        assertEquals("单一来源谈判命中规则必须同时判断其合法例外（single_source_lawfulness），否则会把法定适用情形误报为违规",
                rejectOnClause(METHOD_CLAUSE, "采用单一来源谈判违规", dsl));
    }

    @Test
    void singleSourceNeqLawfulRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"SINGLE_SOURCE_NEGOTIATION\"},"
                + "{\"field\":\"single_source_lawfulness\",\"op\":\"neq\",\"value\":\"LAWFUL\"}]";
        assertEquals("合法性派生字段不得用 neq/not_in LAWFUL 合并不同处置；请按取值拆条：无法自动确认合法时用 lawfulness eq UNVERIFIED 生成 reviewRequired=true 规则并填写 checkHint（字段取值域含 UNLAWFUL 时再单独生成 eq UNLAWFUL 的确定违规规则）",
                rejectOnClause(METHOD_CLAUSE, "采用单一来源谈判违规", dsl));
    }

    @Test
    void singleSourceUnverifiedPassesAndUnlawfulRejected() throws Exception {
        String unlawful = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"SINGLE_SOURCE_NEGOTIATION\"},"
                + "{\"field\":\"single_source_lawfulness\",\"op\":\"eq\",\"value\":\"UNLAWFUL\"}]";
        String unverified = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"SINGLE_SOURCE_NEGOTIATION\"},"
                + "{\"field\":\"single_source_lawfulness\",\"op\":\"eq\",\"value\":\"UNVERIFIED\"}]";
        assertEquals("单一来源合法性取值非法：UNLAWFUL",
                rejectOnClause(METHOD_CLAUSE, "采用单一来源谈判违规", unlawful));
        assertNull(rejectOnClause(METHOD_CLAUSE, "采用单一来源谈判无法核验", unverified));
    }

    @Test
    void directAgreementEqAndInWithoutLawfulnessRejected() throws Exception {
        String eq = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"DIRECT_AGREEMENT\"}]";
        String in = "[{\"field\":\"lease_trade_method\",\"op\":\"in\",\"value\":[\"DIRECT_AGREEMENT\"]}]";
        String reason = "直接协议命中规则必须同时判断其合法例外（direct_agreement_lawfulness），否则会把法定适用情形误报为违规";
        assertEquals(reason, rejectOnClause(METHOD_CLAUSE, "采用直接协议违规", eq));
        assertEquals(reason, rejectOnClause(METHOD_CLAUSE, "采用直接协议违规", in));
    }

    @Test
    void directAgreementNeqLawfulRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"DIRECT_AGREEMENT\"},"
                + "{\"field\":\"direct_agreement_lawfulness\",\"op\":\"neq\",\"value\":\"LAWFUL\"}]";
        String notIn = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"DIRECT_AGREEMENT\"},"
                + "{\"field\":\"direct_agreement_lawfulness\",\"op\":\"not_in\",\"value\":[\"LAWFUL\"]}]";
        String reason = "合法性派生字段不得用 neq/not_in LAWFUL 合并不同处置；请按取值拆条：无法自动确认合法时用 lawfulness eq UNVERIFIED 生成 reviewRequired=true 规则并填写 checkHint（字段取值域含 UNLAWFUL 时再单独生成 eq UNLAWFUL 的确定违规规则）";
        assertEquals(reason, rejectOnClause(METHOD_CLAUSE, "采用直接协议违规", dsl));
        assertEquals(reason, rejectOnClause(METHOD_CLAUSE, "采用直接协议违规", notIn));
    }

    @Test
    void directAgreementUnverifiedPassesAndUnlawfulRejected() throws Exception {
        String unlawful = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"DIRECT_AGREEMENT\"},"
                + "{\"field\":\"direct_agreement_lawfulness\",\"op\":\"eq\",\"value\":\"UNLAWFUL\"}]";
        String unverified = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"DIRECT_AGREEMENT\"},"
                + "{\"field\":\"direct_agreement_lawfulness\",\"op\":\"eq\",\"value\":\"UNVERIFIED\"}]";
        assertEquals("直接协议合法性取值非法：UNLAWFUL",
                rejectOnClause(METHOD_CLAUSE, "采用直接协议违规", unlawful));
        assertNull(rejectOnClause(METHOD_CLAUSE, "采用直接协议无法核验", unverified));
    }

    @Test
    void explicitTradeMethodNameUsingTradeMethodEnumRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"OTHER\"}]";
        assertEquals("方案/文件应当明确交易方式属于应载明事项，使用 declaration_material 的 submitted/stated 表达，不能用 lease_trade_method 枚举判定",
                rejectOnClause(METHOD_CLAUSE, "招租方案未明确交易方式", dsl));
    }

    @Test
    void thresholdClauseWithoutNoticePasses() throws Exception {
        String clause = "集体企业财产对外招租符合以下标准之一的，原则上应当通过公共资源交易平台公开招租："
                + "单宗或者一次性招租的财产，月租金底价拟在50万元以上的。";
        String dsl = "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},"
                + "{\"field\":\"nonpublic_lawfulness\",\"op\":\"eq\",\"value\":\"UNLAWFUL\"}]";
        assertNull(rejectOnClause(clause, "月租金底价50万元以上未公开招租", dsl),
                "门槛条款不含公告主题词，招租方式字段照常放行");
    }

    private static final String SUBLEASE_CLAUSE =
            "租赁合同原则上约定承租人不得转租、分租。因出租作为保障性住房、拟建产业园区等情形的，"
                    + "公司可以同意承租人将租赁集体资产转租、分租并在招租方案中明确，"
                    + "但租赁合同应当明确承租人不得实施虚增面积、违法加收水电和燃气费等行为。";

    @Test
    void subleaseClauseFalseWithoutSupportRejected() throws Exception {
        String dsl = "[{\"field\":\"sublease_clause\",\"op\":\"eq\",\"value\":false}]";
        assertEquals("合同未约定不得转租的命中规则必须同时核验转租、分租合法例外（sublease_support），不能只判合同条款",
                rejectOnClause(SUBLEASE_CLAUSE, "租赁合同未明确不得转租分租", dsl));
    }

    @Test
    void subleaseClauseFalseWithoutMaterialRejected() throws Exception {
        String dsl = "[{\"field\":\"sublease_clause\",\"op\":\"eq\",\"value\":false},"
                + "{\"field\":\"sublease_support\",\"op\":\"neq\",\"value\":\"COMPLETE\"}]";
        assertEquals("合同未约定不得转租的命中规则必须同时核对租赁合同是否明确禁止虚增面积、违法加收水电和燃气费等行为（declaration_material stated）",
                rejectOnClause(SUBLEASE_CLAUSE, "租赁合同未明确不得转租分租", dsl));
    }

    @Test
    void subleaseMergedRulePasses() throws Exception {
        String dsl = "[{\"field\":\"sublease_clause\",\"op\":\"eq\",\"value\":false},"
                + "{\"field\":\"sublease_support\",\"op\":\"neq\",\"value\":\"COMPLETE\"},"
                + "{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"租赁合同\","
                + "\"content\":\"承租人不得实施虚增面积、违法加收水电和燃气费等行为\"}]";
        assertNull(rejectOnClause(SUBLEASE_CLAUSE, "租赁合同未明确不得转租分租", dsl));
    }

    @Test
    void subleaseSiblingStatedItemNotAffected() throws Exception {
        String clause = "在确认承租人租赁之日起30日内，公司应当与承租人签订书面租赁合同，主要内容包括："
                + "（一）合同当事人的名称、住所、法定代表人；（七）转租、分租约定（如有）。";
        String dsl = "[{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"书面租赁合同\","
                + "\"content\":\"合同当事人的名称、住所、法定代表人\"}]";
        assertNull(rejectOnClause(clause, "租赁合同未载明合同当事人名称", dsl),
                "同一条款下与转租无关的应载明项不得被转租护栏误伤");
    }
}
