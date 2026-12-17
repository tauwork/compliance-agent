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
 * 放宽型但书的租期分档改写：主句裸阈值规则在条款声明
 * 「可以在N年以上，但不得超过M年」形态例外时拆为主档（例外待核查）+ 上限档（必然违规），
 * 主档带人工核查提示（取自被引例外条款项原文）。纯机械变换，模型零参与。
 */
class TieredTermRuleTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    /** 通用放宽型但书条款形态：主句上限 + 例外放宽 + 上限，不绑定任何具体政策。 */
    private static final String CLAUSE_TEXT = "出租财产期限一般不超过10年。"
            + "符合下列情形之一的，出租期限可以在10年以上，但不得超过20年。"
            + "出租人应当在方案中就出租期限形成的依据作出专项说明。";

    private static final String RELAX_TEXT = "符合下列情形之一的，出租期限可以在10年以上，但不得超过20年。";

    private static final String REF_CLAUSE_TEXT = "出租财产有以下情形之一的，可以采用协议方式进行：";

    private Clause clause() {
        Clause clause = new Clause();
        clause.setId(10L);
        clause.setClauseNo("第九条");
        clause.setContent(CLAUSE_TEXT);
        return clause;
    }

    private ClauseItem mainItem() {
        ClauseItem item = new ClauseItem();
        item.setId(100L);
        item.setClauseId(10L);
        item.setItemKey("c9:p1");
        item.setRole("UNRESOLVED");
        item.setItemText("出租财产期限一般不超过10年。");
        return item;
    }

    private ClauseItem relaxItem(String capText) {
        ClauseItem item = new ClauseItem();
        item.setId(101L);
        item.setClauseId(10L);
        item.setItemKey("c9:p2");
        item.setRole(ClauseItem.PERMISSION);
        item.setItemText(capText);
        return item;
    }

    private Clause refClause(long id, String clauseNo, String content) {
        Clause ref = new Clause();
        ref.setId(id);
        ref.setClauseNo(clauseNo);
        ref.setContent(content);
        return ref;
    }

    private ClauseItem refItem(long id, long clauseId, String text) {
        ClauseItem item = new ClauseItem();
        item.setId(id);
        item.setClauseId(clauseId);
        item.setItemKey("ref:" + id);
        item.setRole("UNRESOLVED");
        item.setItemText(text);
        return item;
    }

    private List<Rule> tier(String dsl, Clause clause, List<ClauseItem> batch,
                            List<ClauseItem> allItems, Map<Long, List<Clause>> refs,
                            Map<Long, RuleCoverageService.GapInfo> gaps) throws Exception {
        return service.tieredTermRules(new Policy(), clause, mainItem(), "出租期限超过10年", true,
                "出租财产期限一般不超过10年", "lease", om.readTree(dsl), batch, allItems, refs, gaps, null);
    }

    @Test
    void relaxedButBookSplitsIntoTierAndCap() throws Exception {
        Clause clause = clause();
        ClauseItem relax = relaxItem(RELAX_TEXT);
        Clause ref = refClause(900L, "第六条", REF_CLAUSE_TEXT);
        List<ClauseItem> allItems = new ArrayList<>(List.of(mainItem(), relax,
                refItem(9001L, 900L, "党政机关及其派出机构、学校和医院等行政事业单位承租使用的；"),
                refItem(9002L, 900L, "用于公共公益事业的；")));
        Map<Long, List<Clause>> refs = Map.of(101L, List.of(ref));
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = tier("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]",
                clause, List.of(mainItem(), relax), allItems, refs, gaps);

        assertEquals(2, out.size());
        Rule tierRule = out.get(0);
        assertEquals("出租期限超过10年（未满20年，例外待核查）", tierRule.getName());
        assertEquals("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120},"
                + "{\"field\":\"lease_term_months\",\"op\":\"lte\",\"value\":240}]", tierRule.getDsl());
        assertEquals(true, tierRule.getReviewRequired());
        assertTrue(tierRule.getCheckHint().startsWith("请核实本次是否属于下列例外情形。符合任一情形的，不构成违规。依据："));
        assertTrue(tierRule.getCheckHint().contains(RELAX_TEXT));
        assertTrue(tierRule.getCheckHint().contains("「第六条」"));
        assertTrue(tierRule.getCheckHint().contains("党政机关"));
        assertTrue(tierRule.getCheckHint().contains("公共公益事业"));
        assertFalse(tierRule.getCheckHint().contains("承租方"));
        assertFalse(tierRule.getCheckHint().contains("放宽上限"));
        Rule capRule = out.get(1);
        assertEquals("出租期限超过20年", capRule.getName());
        assertEquals("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":240}]", capRule.getDsl());
        assertEquals(false, capRule.getReviewRequired());
        assertNull(capRule.getCheckHint());
        assertTrue(gaps.isEmpty());
    }

    @Test
    void chineseNumeralCapIsParsed() throws Exception {
        Clause clause = clause();
        ClauseItem relax = relaxItem("符合下列情形之一的，出租期限可以在10年以上，但不得超过二十年。");
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = tier("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]",
                clause, List.of(mainItem(), relax), List.of(mainItem(), relax), Map.of(), gaps);

        assertEquals(2, out.size());
        assertTrue(out.get(0).getDsl().contains("\"value\":240"));
    }

    @Test
    void noRelaxClauseKeepsSingleRule() throws Exception {
        Clause clause = clause();
        clause.setContent("出租财产期限一般不超过10年。");
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = tier("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]",
                clause, List.of(mainItem()), List.of(mainItem()), Map.of(), gaps);

        assertNull(out);
        assertTrue(gaps.isEmpty());
    }

    @Test
    void unparseableCapFailsClosed() throws Exception {
        Clause clause = clause();
        ClauseItem relax = relaxItem("符合下列情形之一的，出租期限可以在10年以上。");
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = tier("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]",
                clause, List.of(mainItem(), relax), List.of(mainItem(), relax), Map.of(), gaps);

        assertTrue(out.isEmpty());
        assertEquals("invalid_dsl", gaps.get(100L).reasonCode());
    }

    @Test
    void capNotAboveBaseKeepsSingleRule() throws Exception {
        Clause clause = clause();
        ClauseItem relax = relaxItem(RELAX_TEXT);
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = tier("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":240}]",
                clause, List.of(mainItem(), relax), List.of(mainItem(), relax), Map.of(), gaps);

        assertNull(out);
        assertTrue(gaps.isEmpty());
    }

    @Test
    void nonBareDslIsNotTouched() throws Exception {
        Clause clause = clause();
        ClauseItem relax = relaxItem(RELAX_TEXT);
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();

        List<Rule> out = tier("[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120},"
                + "{\"field\":\"lease_term_months\",\"op\":\"lte\",\"value\":240}]",
                clause, List.of(mainItem(), relax), List.of(mainItem(), relax), Map.of(), gaps);

        assertNull(out);
        assertTrue(gaps.isEmpty());
    }
}
