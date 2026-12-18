package com.pcmvp.rule.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleCategory;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.ClauseItemExcerptMapper;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.model.ClauseItemExcerpt;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 出处展示收窄：整条 quote 按模型引用 / 规则 itemId 定位对应条款项及其区间。 */
class RuleSourceItemTest {

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        TableInfoHelper.initTableInfo(assistant, Rule.class);
        TableInfoHelper.initTableInfo(assistant, RuleSet.class);
        TableInfoHelper.initTableInfo(assistant, RuleCategory.class);
        TableInfoHelper.initTableInfo(assistant, RuleSource.class);
    }

    private final RuleMapper mapper = mock(RuleMapper.class);
    private final RuleCategoryMapper categoryMapper = mock(RuleCategoryMapper.class);
    private final RuleSetMapper setMapper = mock(RuleSetMapper.class);
    private final RuleSourceMapper sourceMapper = mock(RuleSourceMapper.class);
    private final ClauseItemExcerptMapper clauseItemExcerpts = mock(ClauseItemExcerptMapper.class);
    private final DroolsEvalService evalService = mock(DroolsEvalService.class);
    private final RuleService service =
            new RuleService(mapper, categoryMapper, setMapper, sourceMapper, clauseItemExcerpts, evalService);

    private static ClauseItemExcerpt item(long id, long clauseId, String text) {
        ClauseItemExcerpt item = new ClauseItemExcerpt();
        item.setId(id);
        item.setClauseId(clauseId);
        item.setItemText(text);
        return item;
    }

    @Test
    void narrowsWholeClauseToItemMatchedByEvidence() {
        String itemText = "对外租赁物业必须制定物业租赁方案。";
        String quote = "租赁管理\n（一）租赁方案\n" + itemText + "\n（二）租赁审批方式\n分级审批。";
        Rule rule = new Rule();
        rule.setId(10L);
        RuleSource source = new RuleSource();
        source.setRuleId(10L);
        source.setClauseId(85L);
        source.setQuote(quote);
        source.setEvidenceQuote(itemText);
        when(mapper.selectById(10L)).thenReturn(rule);
        when(sourceMapper.selectList(any())).thenReturn(List.of(source));
        when(clauseItemExcerpts.byClauseIds(anyCollection())).thenReturn(List.of(
                item(1427, 85, itemText),
                item(1428, 85, "分级审批。")));

        service.sources(10L);

        assertEquals(itemText, source.getItemText());
        assertEquals(quote.indexOf(itemText), source.getItemStart());
        assertEquals(quote.indexOf(itemText) + itemText.length(), source.getItemEnd());
    }

    @Test
    void includedSourceUsesOwnEvidenceInsteadOfRuleItem() {
        String itemText = "商业金融信息类、住宅类用途的财产，单宗或者一次性招租面积在3000平方米以上的；";
        String quote = "集体企业财产对外招租符合以下标准之一的，原则上应当通过公共资源交易平台公开招租：\n（一）" + itemText
                + "\n（二）其他标准。";
        Rule rule = new Rule();
        rule.setId(11L);
        rule.setItemId(2L);
        RuleSource source = new RuleSource();
        source.setRuleId(11L);
        source.setSourceRole("INCLUDED");
        source.setClauseId(7L);
        source.setQuote(quote);
        source.setEvidenceQuote(itemText);
        when(mapper.selectById(11L)).thenReturn(rule);
        when(sourceMapper.selectList(any())).thenReturn(List.of(source));
        when(clauseItemExcerpts.byClauseIds(anyCollection())).thenReturn(List.of(
                item(1, 7, itemText),
                item(2, 7, "其他标准。")));

        service.sources(11L);

        assertEquals(itemText, source.getItemText());
        assertNotNull(source.getItemStart());
    }

    @Test
    void leavesFieldsEmptyWhenItemNotInsideQuote() {
        String itemText = "对外租赁物业必须制定物业租赁方案。";
        Rule rule = new Rule();
        rule.setId(12L);
        rule.setItemId(1427L);
        RuleSource source = new RuleSource();
        source.setRuleId(12L);
        source.setClauseId(85L);
        source.setQuote("对外租赁物业必须制定物业租赁方案。");
        source.setEvidenceQuote(itemText);
        when(mapper.selectById(12L)).thenReturn(rule);
        when(sourceMapper.selectList(any())).thenReturn(List.of(source));
        when(clauseItemExcerpts.byClauseIds(anyCollection())).thenReturn(List.of(
                item(1427, 85, "对外租赁物业必须制定物业租赁方案。物业租赁方案应包括：租赁基本情况。")));

        service.sources(12L);

        assertNull(source.getItemText());
        assertNull(source.getItemStart());
        assertNull(source.getItemEnd());
    }
}
