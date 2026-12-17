package com.pcmvp.policy.structure.semantic;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则模板匹配引擎：按 clause_item 匹配 semantic-roles.yml 的 ruleTemplates，
 * 产出规则草稿所需的 name / severity / DSL JSON。
 *
 * <p>取代原 DecomposeService.leaseTemplateRules + nonpublicRules 的 Java 硬编码。
 */
@Component
public class RuleTemplateEngine {

    private final SemanticLexiconRegistry lexiconRegistry;
    private final ObjectMapper json = new ObjectMapper();

    public RuleTemplateEngine(SemanticLexiconRegistry lexiconRegistry) {
        this.lexiconRegistry = lexiconRegistry;
    }

    /** 一次调用返回该 (clause, item) 命中的全部模板产出。 */
    public List<Match> match(String clauseNo, String clauseContent, String itemNo, String itemRole, String itemText) {
        List<Match> out = new ArrayList<>();
        List<RuleTemplate> templates = lexiconRegistry.lexicon().getRuleTemplates();
        if (templates == null) {
            return out;
        }
        for (RuleTemplate t : templates) {
            if (!t.matches(clauseNo, clauseContent, itemNo, itemRole, itemText)) {
                continue;
            }
            String severity = com.pcmvp.rule.service.RuleSeverity.normalize(t.getSeverity());
            if (severity == null) {
                throw new IllegalStateException("规则模板级别只能是红/黄：" + t.getSeverity());
            }
            out.add(new Match(t.resolvedName(itemNo), severity, serialize(t.getDsl())));
        }
        return out;
    }

    private String serialize(List<TemplateCondition> conds) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (TemplateCondition c : conds) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("field", c.getField());
            m.put("op", c.getOp());
            m.put("value", c.getValue());
            list.add(m);
        }
        try {
            return json.writeValueAsString(list);
        } catch (Exception e) {
            throw new IllegalStateException("rule template dsl serialize failed", e);
        }
    }

    /** 匹配结果：规则名、严重程度、DSL JSON。 */
    public record Match(String name, String severity, String dslJson) {
    }
}
