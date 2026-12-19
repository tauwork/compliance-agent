package com.pcmvp.agent.service;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归：带前提条件的材料义务，若前提在字段指南中没有可表达的既有字段，
 * 不得省略条件只生成 declaration_material 规则（否则会退化为所有单据都命中），
 * 应把缺少的前提事实写进 needs 落 missing_fact。
 */
class ConditionalMaterialPromptTest {

    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    @Test
    void materialConditionalPremiseMustGoToNeedsWhenNoField() {
        Clause clause = new Clause();
        clause.setClauseNo("第十八条");
        String prompt = service.ruleDraftInstructions(clause, "lease", 2);
        assertTrue(prompt.contains("若该条件前提在字段指南中没有能表达的既有字段，不得省略条件只生成 declaration_material 规则"));
        assertTrue(prompt.contains("应把缺少的前提事实写进 needs（该项不生成规则）"));
        assertFalse(prompt.contains("relet_terms_adjusted"), "本次不新增事实字段");
    }
}
