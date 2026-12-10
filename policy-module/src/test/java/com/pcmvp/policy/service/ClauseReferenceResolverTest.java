package com.pcmvp.policy.service;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.service.ClauseReferenceResolver.ClauseRefResolution;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 条款内引用解析：中文/阿拉伯条号、前缀引用、多引用、悬空引用、款内项引用不误命中。
 * 模式来自 semantic-roles.yml 的 clauseReference 配置，不依赖数据库。
 */
class ClauseReferenceResolverTest {

    private final ClauseReferenceResolver resolver =
            new ClauseReferenceResolver(new SemanticLexiconRegistry("classpath:semantic-roles.yml"));

    private static Clause clause(String no, String content) {
        Clause c = new Clause();
        c.setClauseNo(no);
        c.setContent(content);
        return c;
    }

    @Test
    void resolvesPrefixedChineseArticle() {
        List<ClauseRefResolution> refs = resolver.resolve("不属于本指引第十六条规定情形的。",
                List.of(clause("第十五条", "a"), clause("第十六条", "b")));
        assertEquals(1, refs.size());
        assertEquals("第十六条", refs.get(0).targetNo());
        assertEquals("第十六条", refs.get(0).target().getClauseNo());
    }

    @Test
    void resolvesMultipleReferencesInOneItem() {
        List<ClauseRefResolution> refs = resolver.resolve(
                "符合本指引第六条、第十六条情形之一的，可以协商续租。",
                List.of(clause("第六条", "a"), clause("第十六条", "b")));
        assertEquals(2, refs.size());
        assertEquals("第六条", refs.get(0).target().getClauseNo());
        assertEquals("第十六条", refs.get(1).target().getClauseNo());
    }

    @Test
    void resolvesArabicDigitsAndWhitespace() {
        List<ClauseRefResolution> refs = resolver.resolve("按照第 15 条执行。",
                List.of(clause("第15条", "a")));
        assertEquals(1, refs.size());
        assertEquals("第15条", refs.get(0).target().getClauseNo());
    }

    @Test
    void keepsDanglingReferenceWithNullTarget() {
        List<ClauseRefResolution> refs = resolver.resolve("按照本办法第九条规定执行。",
                List.of(clause("第八条", "a")));
        assertEquals(1, refs.size());
        assertNull(refs.get(0).target(), "条号在本文档不存在时为悬空引用");
        assertEquals("第九条", refs.get(0).targetNo());
    }

    @Test
    void doesNotMatchItemLevelReference() {
        List<ClauseRefResolution> refs = resolver.resolve("按照本款第（二）（三）项的情形处理。",
                List.of(clause("第十五条", "a")));
        assertTrue(refs.isEmpty(), "款内项引用不是条级引用，不解析");
    }

    @Test
    void emptyInputYieldsNoResolution() {
        assertTrue(resolver.resolve(null, List.of(clause("第八条", "a"))).isEmpty());
        assertTrue(resolver.resolve("按照第八条执行。", null).isEmpty());
        assertTrue(resolver.resolve("   ", List.of()).isEmpty());
    }
}
