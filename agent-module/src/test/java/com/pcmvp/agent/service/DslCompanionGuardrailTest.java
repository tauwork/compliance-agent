package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /** 面积分档条款：原文声明了用途类别（接地词「用途」）。 */
    private static final String AREA_TIER_CLAUSE = "集体企业财产对外招租符合以下标准之一的，原则上应当通过公共资源交易平台公开招租："
            + "（一）商业金融信息类、住宅类用途的财产，单宗或者一次性招租面积在3000平方米以上的；"
            + "（二）工业交通仓储类、其他类用途的财产，单宗或者一次性招租面积在5000平方米以上的。";

    @Test
    void areaTierRuleWithoutUseConditionRejected() throws Exception {
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        assertEquals("按用途类别分档的面积规则需要 property_use 条件，不同用途类别的财产会互相误报",
                reject(AREA_TIER_CLAUSE, "大面积财产未公开招租", dsl));
    }

    @Test
    void areaTierRuleWithUseConditionPasses() throws Exception {
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000},"
                + "{\"field\":\"property_use\",\"op\":\"in\",\"value\":[\"COMMERCIAL\",\"RESIDENTIAL\"]}]";
        assertNull(reject(AREA_TIER_CLAUSE, "商业住宅类用途大面积财产未公开招租", dsl),
                "已带用途条件，放行");
    }

    @Test
    void clauseWithoutUseTierPasses() throws Exception {
        String clause = "单宗或者一次性招租的财产，月租金底价拟在50万元以上的，应当通过公共资源交易平台公开招租。";
        String dsl = "[{\"field\":\"monthly_rent\",\"op\":\"gte\",\"value\":50}]";
        assertNull(reject(clause, "月租金底价50万元以上财产未公开招租", dsl),
                "条款没按用途类别分档，不得拦截");
    }

    @Test
    void areaItemIgnoresUseWordInAnotherItem() throws Exception {
        ClauseItem plan = clauseItem(1L, 1, "物业租赁方案应包括：租赁基本情况（包括权属、用途、业态和抵押等情况）。");
        ClauseItem intro = clauseItem(2L, 2, "公司财产对外招租符合以下标准之一的，原则上应当通过公共资源交易平台公开招租。");
        ClauseItem area = clauseItem(3L, 3, "单宗或者一次性招租面积在3000平方米以上的；");
        String ground = service.companionItemGround(area, List.of(plan, intro, area));
        assertTrue(ground.contains("3000平方米"));
        assertTrue(ground.contains("符合以下标准"));
        assertFalse(ground.contains("权属、用途"));
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        assertNull(reject(plan.getItemText() + intro.getItemText() + area.getItemText(),
                "大面积财产未公开招租", dsl, ground),
                "同一条款其他事项里的「用途」不算这一项声明了用途分档");
    }

    @Test
    void useCategoryOnTheItemStillRequiresPropertyUse() throws Exception {
        ClauseItem intro = clauseItem(1L, 1, "集体企业财产对外招租符合以下标准之一的，原则上应当通过公共资源交易平台公开招租：");
        ClauseItem area = clauseItem(2L, 2, "商业金融信息类、住宅类用途的财产，单宗或者一次性招租面积在3000平方米以上的；");
        String ground = service.companionItemGround(area, List.of(intro, area));
        String dsl = "[{\"field\":\"lease_area_sqm\",\"op\":\"gte\",\"value\":3000}]";
        assertEquals("按用途类别分档的面积规则需要 property_use 条件，不同用途类别的财产会互相误报",
                reject(intro.getItemText() + area.getItemText(), "大面积财产未公开招租", dsl, ground));
    }

    @Test
    void childItemPromptCarriesParentContext() {
        ClauseItem parent = clauseItem(10L, 1, "清单内容包括但不限于：");
        parent.setItemKey("k-parent");
        ClauseItem child = clauseItem(11L, 2, "具体事项一；");
        child.setItemKey("k-child");
        child.setParentId(10L);
        Clause clause = new Clause();
        clause.setClauseNo("三、");
        Map<Long, ClauseItem> byId = DecomposeService.itemsById(List.of(parent, child));
        String prompt = service.itemPromptBlock(child, clause, byId);
        assertTrue(prompt.contains("上级项上下文：清单内容包括但不限于："), prompt);
        assertTrue(prompt.contains("具体事项一；"), prompt);
        String parentPrompt = service.itemPromptBlock(parent, clause, byId);
        assertFalse(parentPrompt.contains("上级项上下文"), "无父项时不输出上级项上下文");
    }

    @Test
    void companionGroundContainsAncestorText() {
        ClauseItem parent = clauseItem(20L, 1, "清单内容包括但不限于：");
        ClauseItem child = clauseItem(21L, 2, "具体事项一；");
        child.setParentId(20L);
        String ground = service.companionItemGround(child, List.of(parent, child));
        assertTrue(ground.contains("清单内容包括但不限于："), ground);
        assertTrue(ground.contains("具体事项一；"), ground);
    }

    private static ClauseItem clauseItem(long id, int seq, String text) {
        ClauseItem item = new ClauseItem();
        item.setId(id);
        item.setClauseId(80L);
        item.setSeq(seq);
        item.setItemText(text);
        return item;
    }

    private String reject(String clauseText, String ruleName, String dsl, String itemGround) throws Exception {
        Clause clause = new Clause();
        clause.setContent(clauseText);
        return service.dslRejectReason(om.readTree(dsl), "lease", ruleName, clause, Set.of(), itemGround);
    }

    private String reject(String clauseText, String ruleName, String dsl) throws Exception {
        Clause clause = new Clause();
        clause.setContent(clauseText);
        return service.dslRejectReason(om.readTree(dsl), "lease", ruleName, clause);
    }
}
