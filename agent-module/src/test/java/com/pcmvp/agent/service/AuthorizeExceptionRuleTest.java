package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.service.RuleCoverageService;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import com.pcmvp.rule.domain.Rule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 公开招租义务规则的例外关联改写：草稿 DSL 含 lease_method=NON_PUBLIC 且本政策存在
 * 「可以…协议方式进行/直接协议方式」型授权例外条款时，剥离 nonpublic_lawfulness（跨政策混用），
 * 改挂人工核查提示（例外清单逐字取自本政策授权例外条款项原文）。纯机械变换，模型零参与。
 */
class AuthorizeExceptionRuleTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    private static final String GATE_DSL = "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50},"
            + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},"
            + "{\"field\":\"nonpublic_lawfulness\",\"op\":\"eq\",\"value\":\"UNLAWFUL\"}]";

    private Clause gateClause() {
        Clause clause = new Clause();
        clause.setId(10L);
        clause.setClauseNo("第五条");
        clause.setContent("集体企业财产对外招租符合以下标准之一的，原则上应当通过公共资源交易平台公开招租："
                + "单宗或者一次性招租的财产，月租金底价拟在50万元以上的。");
        return clause;
    }

    private ClauseItem gateItem() {
        ClauseItem item = new ClauseItem();
        item.setId(100L);
        item.setClauseId(10L);
        item.setItemKey("c5:i3");
        item.setRole("OBLIGATION");
        item.setItemText("单宗或者一次性招租的财产，月租金底价拟在50万元以上的。");
        return item;
    }

    private Clause authorizeClause(long id, String clauseNo, String intro) {
        Clause clause = new Clause();
        clause.setId(id);
        clause.setClauseNo(clauseNo);
        clause.setContent(intro);
        return clause;
    }

    private ClauseItem item(long id, long clauseId, String text) {
        ClauseItem item = new ClauseItem();
        item.setId(id);
        item.setClauseId(clauseId);
        item.setItemKey("i" + id);
        item.setRole("UNRESOLVED");
        item.setItemText(text);
        return item;
    }

    /** 授权例外条款形态（通用，不绑定具体政策）：列举引导句 + 分项。 */
    private List<Clause> authorizeClauses() {
        return List.of(authorizeClause(900L, "第六条",
                "集体企业出租财产有以下情形之一的，可以不通过公共资源交易平台，直接采用协议方式进行："));
    }

    private List<ClauseItem> itemsWithAuthorize() {
        List<ClauseItem> all = new ArrayList<>();
        all.add(gateItem());
        all.add(item(901L, 900L,
                "集体企业出租财产有以下情形之一的，可以不通过公共资源交易平台，直接采用协议方式进行："));
        all.add(item(902L, 900L, "党政机关及其派出机构、学校和医院等行政事业单位，社区党委和工作站（居委会）承租使用的；"));
        all.add(item(903L, 900L, "用于公共交通设施、保障性住房、残疾人和养老服务等公共公益事业的；"));
        all.add(item(904L, 900L, "用于输油、输气、通信管道或者输电设备等公用事业的；"));
        all.add(item(905L, 900L, "区政府或者其授权部门同意的其他情形。"));
        return all;
    }

    private List<Rule> rewrite(String dsl, List<Clause> allClauses, List<ClauseItem> allItems,
                               Map<Long, RuleCoverageService.GapInfo> gaps) throws Exception {
        return service.authorizeExceptionRules(new Policy(), gateClause(), gateItem(),
                "月租金底价超50万元未公开招租", true, "月租金底价拟在50万元以上", "lease",
                om.readTree(dsl), allItems, allClauses, Map.of(), gaps, null);
    }

    @Test
    void authorizeClauseStripsGateAndAttachesHint() throws Exception {
        List<Clause> allClauses = new ArrayList<>();
        allClauses.add(gateClause());
        allClauses.addAll(authorizeClauses());
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = rewrite(GATE_DSL, allClauses, itemsWithAuthorize(), gaps);

        assertEquals(1, out.size());
        Rule rule = out.get(0);
        assertEquals("月租金底价超50万元未公开招租（例外待核查）", rule.getName());
        assertEquals(true, rule.getReviewRequired());
        // 剥离混用：nonpublic_lawfulness 条件不再出现
        assertFalse(rule.getDsl().contains("nonpublic_lawfulness"));
        assertEquals("[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]", rule.getDsl());
        // 句式不写死交易方式；例外清单逐字取自本政策授权例外条款项原文
        assertEquals("请核实本次是否属于下列例外情形。符合任一情形的，不构成违规。依据：「第六条」"
                + "集体企业出租财产有以下情形之一的，可以不通过公共资源交易平台，直接采用协议方式进行："
                + "党政机关及其派出机构、学校和医院等行政事业单位，社区党委和工作站（居委会）承租使用的；"
                + "用于公共交通设施、保障性住房、残疾人和养老服务等公共公益事业的；"
                + "用于输油、输气、通信管道或者输电设备等公用事业的；"
                + "区政府或者其授权部门同意的其他情形。", rule.getCheckHint());
        assertFalse(rule.getCheckHint().contains("非公开招租"));
        assertFalse(rule.getCheckHint().contains("：；"));
        assertFalse(rule.getCheckHint().contains("；；"));
        // 提示语不得引用其他政策的非公开理由枚举
        assertFalse(rule.getCheckHint().contains("nonpublic"));
        assertTrue(gaps.isEmpty());
    }

    @Test
    void nonpublicReasonListStyleIsNotAuthorize() throws Exception {
        // 政策 4 第十二条形态：「可以采取非公开招租的方式」是理由清单，不是平台外协议授权
        Clause clause = authorizeClause(910L, "第十二条", "以下情形可以采取非公开招租的方式：");
        List<ClauseItem> all = new ArrayList<>();
        all.add(gateItem());
        all.add(item(911L, 910L, "以下情形可以采取非公开招租的方式："));
        all.add(item(912L, 910L, "涉及国计民生等特殊要求或具有公益性的物业出租；"));
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = rewrite(GATE_DSL, List.of(gateClause(), clause), all, gaps);

        assertNull(out);
        assertTrue(gaps.isEmpty());
    }

    @Test
    void noAuthorizeClauseKeepsDraft() throws Exception {
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = rewrite(GATE_DSL, List.of(gateClause()), List.of(gateItem()), gaps);

        assertNull(out);
        assertTrue(gaps.isEmpty());
    }

    @Test
    void noNonPublicConditionNotTouched() throws Exception {
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = rewrite("[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50}]",
                List.of(gateClause()), itemsWithAuthorize(), gaps);

        assertNull(out);
        assertTrue(gaps.isEmpty());
    }

    @Test
    void guardFailureFailsClosed() throws Exception {
        // 阈值 0 触发恒真护栏：改写后重过全部护栏，失败落 gap（fail-closed）
        List<Clause> allClauses = new ArrayList<>();
        allClauses.add(gateClause());
        allClauses.addAll(authorizeClauses());
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = rewrite("[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":0},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]",
                allClauses, itemsWithAuthorize(), gaps);

        assertTrue(out.isEmpty());
        assertEquals("invalid_dsl", gaps.get(100L).reasonCode());
    }

    @Test
    void gateAlreadyStrippedStillAttachesHint() throws Exception {
        // 草稿本就不带 nonpublic_lawfulness 时（未来重拆可能直接生成两条件形状），仍挂例外核查提示
        List<Clause> allClauses = new ArrayList<>();
        allClauses.add(gateClause());
        allClauses.addAll(authorizeClauses());
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = rewrite("[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"}]",
                allClauses, itemsWithAuthorize(), gaps);

        assertEquals(1, out.size());
        assertEquals("月租金底价超50万元未公开招租（例外待核查）", out.get(0).getName());
        assertTrue(out.get(0).getCheckHint().contains("「第六条」"));
        assertTrue(gaps.isEmpty());
    }

    @Test
    void strippedDuplicatesAreDeduped() throws Exception {
        // 原草稿按 UNLAWFUL/UNVERIFIED 拆成两条互斥规则，剥离 nonpublic_lawfulness 后条件相同，只保留一条
        List<Clause> allClauses = new ArrayList<>();
        allClauses.add(gateClause());
        allClauses.addAll(authorizeClauses());
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();
        String unverifiedDsl = "[{\"field\":\"monthly_rent\",\"op\":\"gt\",\"value\":50},"
                + "{\"field\":\"lease_method\",\"op\":\"eq\",\"value\":\"NON_PUBLIC\"},"
                + "{\"field\":\"nonpublic_lawfulness\",\"op\":\"eq\",\"value\":\"UNVERIFIED\"}]";

        List<Rule> out = new ArrayList<>();
        DecomposeService.addAuthorizedRules(out, rewrite(GATE_DSL, allClauses, itemsWithAuthorize(), gaps));
        DecomposeService.addAuthorizedRules(out, rewrite(unverifiedDsl, allClauses, itemsWithAuthorize(), gaps));

        assertEquals(1, out.size());
        assertEquals("月租金底价超50万元未公开招租（例外待核查）", out.get(0).getName());
        assertTrue(gaps.isEmpty());
    }

    @Test
    void authorizeMatcherCoversDirectAgreementForm() {
        assertTrue(DecomposeService.isAuthorizeExceptionText(
                "公司对外出租集体资产有以下情形之一的，可以采用直接协议方式。"));
        assertTrue(DecomposeService.isAuthorizeExceptionText(
                "集体企业出租财产有以下情形之一的，可以不通过公共资源交易平台，直接采用协议方式进行："));
        assertFalse(DecomposeService.isAuthorizeExceptionText("以下情形可以采取非公开招租的方式："));
        assertFalse(DecomposeService.isAuthorizeExceptionText("出租财产期限一般不超过10年。"));
    }
}
