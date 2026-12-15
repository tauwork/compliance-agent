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
}
