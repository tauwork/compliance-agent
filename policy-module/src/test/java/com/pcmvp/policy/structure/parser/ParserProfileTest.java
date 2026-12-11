package com.pcmvp.policy.structure.parser;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 加强版 default profile 验证：中文括号项与数字括号项统一由唯一通用 profile 识别，
 * 不存在按政策定制的 profile。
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

    private final ParserProfileRegistry registry = new ParserProfileRegistry(
            "classpath:parser-profiles.yml", "lease-default");

    @Test
    void defaultProfileRecognizesNumericParenItems() {
        List<DocumentNode> nodes = parser.parse(clause("""
                （1）第一项条件；
                （2）第二项条件；
                """), registry.defaultProfile());

        assertEquals(List.of("（1）", "（2）"), markers(nodes, DocumentNode.ITEM));
        assertEquals(List.of(1, 2), nodes.stream()
                .filter(n -> DocumentNode.ITEM.equals(n.nodeType()))
                .map(DocumentNode::markerSeq).toList());
        assertEquals("第一项条件；", nodes.get(0).text());
    }

    @Test
    void defaultProfileStillRecognizesChineseParenItemsAndSubItems() {
        List<DocumentNode> nodes = parser.parse(clause("""
                （一）出租方应履行下列义务：
                1.按期交付房屋；
                2.保证房屋适租。
                （二）承租方应按期支付租金。
                """), registry.defaultProfile());

        assertEquals(List.of("（一）", "（二）"), markers(nodes, DocumentNode.ITEM));
        assertEquals(List.of("1.", "2."), markers(nodes, DocumentNode.SUBITEM));
    }

    @Test
    void registryExposesOnlyTheGenericDefaultProfile() {
        assertEquals(List.of("lease-default"), registry.codes());
        assertEquals("lease-default", registry.resolve(null).getCode());
        assertThrows(IllegalArgumentException.class,
                () -> registry.resolve("lease-numeric-paren"));
    }

    @Test
    void numericParenItemReferenceIsRecognized() {
        ParserProfile profile = registry.defaultProfile();
        List<java.util.regex.Pattern> patterns = profile.getItemReferenceRegexes().stream()
                .map(java.util.regex.Pattern::compile).toList();

        assertTrue(patterns.stream().anyMatch(p -> p.matcher("（1）").find()));
        assertTrue(patterns.stream().anyMatch(p -> p.matcher("（三）").find()));
    }
}
