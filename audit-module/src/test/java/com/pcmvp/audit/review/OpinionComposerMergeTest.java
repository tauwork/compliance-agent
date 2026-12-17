package com.pcmvp.audit.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.model.RuleHit;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OpinionComposerMergeTest {

    @Test
    void sameMergeKeyProducesOneOpinionWithAllSources() throws Exception {
        Rule publicRule = rule("P-1", "公共规则", "PUBLIC", "公共条款");
        Rule companyRule = rule("C-1", "公司规则", "COMPANY", "公司条款");

        RuleMapper rules = mock(RuleMapper.class);
        when(rules.selectList(any())).thenReturn(List.of(publicRule, companyRule));
        OpinionComposer composer = new OpinionComposer(rules, mock(ClauseMapper.class), mock(PolicyMapper.class));

        String json = composer.render(
                List.of(new RuleHit("C-1", "公司规则", "黄", 0),
                        new RuleHit("P-1", "公共规则", "黄", 0)),
                Map.of(), null, List.of(), List.of());

        JsonNode arr = new ObjectMapper().readTree(json);
        assertEquals(1, arr.size());
        assertEquals("C-1", arr.get(0).path("code").asText());
        assertEquals(2, arr.get(0).path("mergedCount").asInt());
        assertEquals(2, arr.get(0).path("sources").size());
        assertEquals("COMPANY", arr.get(0).path("tier").asText());
    }

    private Rule rule(String code, String name, String tier, String clauseRef) {
        Rule rule = new Rule();
        rule.setId((long) code.hashCode());
        rule.setCode(code);
        rule.setName(name);
        rule.setReviewRequired(true);
        rule.setTier(tier);
        rule.setMergeKey("lease|PATH_GATE|THRESHOLD|LEASING|");
        rule.setClauseRef(clauseRef);
        return rule;
    }
}
