package com.pcmvp.policy.structure.parser;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * profile 外置验证：同一份文本，只换 profile，不改 Java。
 */
class ParserProfileTest {

    private final LeaseStructureParser parser = new LeaseStructureParser();

    private static ClauseText clause(String content) {
        return new ClauseText(18L, 900L, "18:测试:1", "测试", content);
    }

    private static List<String> markers(List<DocumentNode> nodes, String type) {
        return nodes.stream().filter(n -> type.equals(n.nodeType()))
                .map(DocumentNode::marker).toList();
    }

    @Test
    void defaultProfileDoesNotRecognizeNumericParenItems() {
        List<DocumentNode> nodes = parser.parse(clause("""
                （1）第一项条件；
                （2）第二项条件；
                """));

        assertTrue(markers(nodes, DocumentNode.ITEM).isEmpty());
        assertFalse(nodes.stream().anyMatch(n -> "（1）".equals(n.marker())));
    }

    @Test
    void numericParenProfileRecognizesNumericItemsWithoutJavaChange() {
        List<DocumentNode> nodes = parser.parse(clause("""
                （1）第一项条件；
                （2）第二项条件；
                """), ParserProfile.leaseNumericParen());

        assertEquals(List.of("（1）", "（2）"), markers(nodes, DocumentNode.ITEM));
        assertEquals(List.of(1, 2), nodes.stream()
                .filter(n -> DocumentNode.ITEM.equals(n.nodeType()))
                .map(DocumentNode::markerSeq).toList());
        assertEquals("第一项条件；", nodes.get(0).text());
    }

    @Test
    void circledProfileRecognizesCircledSubItems() {
        List<DocumentNode> nodes = parser.parse(clause("""
                （一）可以采取以下方式：
                ①第一种方式；
                ②第二种方式。
                """), ParserProfile.leaseCircled());

        assertEquals(List.of("（一）"), markers(nodes, DocumentNode.ITEM));
        assertEquals(List.of("①", "②"), markers(nodes, DocumentNode.SUBITEM));
        assertEquals(List.of(1, 2), nodes.stream()
                .filter(n -> DocumentNode.SUBITEM.equals(n.nodeType()))
                .map(DocumentNode::markerSeq).toList());
    }

    @Test
    void articleItemProfileRecognizesArticleStyleItems() {
        List<DocumentNode> nodes = parser.parse(clause("""
                第一项 条件一；
                第二项 条件二。
                """), ParserProfile.leaseArticleItem());

        assertEquals(List.of("第一项", "第二项"), markers(nodes, DocumentNode.ITEM));
        assertEquals(List.of(1, 2), nodes.stream()
                .filter(n -> DocumentNode.ITEM.equals(n.nodeType()))
                .map(DocumentNode::markerSeq).toList());
    }

    @Test
    void registryLoadsExternalProfiles() {
        ParserProfileRegistry registry = new ParserProfileRegistry(
                "classpath:parser-profiles.yml", "lease-default");

        assertEquals(List.of("lease-default", "lease-numeric-paren", "lease-circled",
                "lease-article-item", "lease-combined"), registry.codes());
        assertEquals("lease-numeric-paren",
                registry.resolve("lease-numeric-paren").getCode());
    }
}
