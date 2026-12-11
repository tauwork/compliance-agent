package com.pcmvp.policy.structure.parser;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaseStructureParserTest {

    private final LeaseStructureParser parser = new LeaseStructureParser();

    private ClauseText clause(long id, String no, String content) {
        return new ClauseText(17L, id, "17:" + no + ":1", no, content);
    }

    private static void assertInvariant(ClauseText clause, List<DocumentNode> nodes) {
        String content = clause.content().replace("\r\n", "\n").replace('\r', '\n');
        for (DocumentNode n : nodes) {
            assertEquals(content.substring(n.charStart(), n.charEnd()), n.text(),
                    "text must equal clause.content substring for " + n.nodeKey());
        }
    }

    @Test
    void repeatedArticleNumbersDoNotShareANodeKey() {
        ClauseText first = new ClauseText(8L, 22L, null, "第二十二条", "履行出资人职责。");
        ClauseText cited = new ClauseText(8L, 29L, null, "第二十二条", "第一款第一项规定的企业管理者。");
        List<DocumentNode> nodes = parser.parsePolicy(8L, List.of(first, cited)).nodes();
        assertEquals(2, nodes.size());
        assertEquals(2, nodes.stream().map(DocumentNode::nodeKey).distinct().count());
    }

    @Test
    void parses17Article14WithoutReferenceFragments() {
        ClauseText c = clause(354, "第十四条", """
                公司可以按照以下交易方式选择承租人：
                （一）产生3个以上符合条件的意向承租人的，可以采用公开招标、竞价或者竞争性谈判方式；
                （二）只产生2个符合条件的意向承租人的，可以采用竞价或者竞争性谈判方式；
                （三）仅产生1个符合条件的意向承租人的，可以采用单一来源谈判方式。
                公司在编制交易方案时，应当明确交易方式。在选择交易方式时，本条款第（一）项、第（二）项、第（三）项方式应当结合适用。
                本条款第（一）项、第（二）项可以单独适用；不属于本实施细则第六条规定情形的，不得直接采用单一来源谈判方式。
                """);
        List<DocumentNode> nodes = parser.parse(c);

        assertEquals(6, nodes.size());
        assertEquals(List.of("（一）", "（二）", "（三）"),
                nodes.stream().filter(n -> DocumentNode.ITEM.equals(n.nodeType()))
                        .map(DocumentNode::marker).toList());
        assertFalse(nodes.stream().anyMatch(n -> n.text().startsWith("项、第")));
        assertFalse(nodes.stream().anyMatch(n -> n.text().startsWith("项的情形处理")));
        assertTrue(nodes.stream().anyMatch(n -> n.text().contains("单一来源谈判方式。")));
        assertEquals(6, nodes.stream().mapToInt(n -> n.edges().size()).sum());
        assertInvariant(c, nodes);
    }

    @Test
    void parses20Article15WithConsecutiveItemReferences() {
        ClauseText c = new ClauseText(20L, 390L, "20:第15条:1", "第十五条", """
                集体企业可以按照以下交易方式选择承租人：
                （一）产生3个以上符合条件的意向承租人的，可以采用公开招标、竞价或者竞争性谈判方式；不足3个的，可以
                重新招租，也可以按照本款第（二）（三）项的情形处理；
                （二）产生2个符合条件的意向承租人的，可以采用竞价或者竞争性谈判方式；不足2个的，可以重新招租，也可
                以按照本款第（三）项的情形处理；
                （三）仅产生1个符合条件的意向承租人的，可以采用单一来源谈判方式。
                集体企业在编制交易方案时，应当明确交易方式。不属于本指引第十六条规定情形的，不得直接采用单一来源谈
                判方式。
                """);
        List<DocumentNode> nodes = parser.parse(c);

        assertEquals(5, nodes.size());
        assertEquals(List.of("（一）", "（二）", "（三）"),
                nodes.stream().filter(n -> DocumentNode.ITEM.equals(n.nodeType()))
                        .map(DocumentNode::marker).toList());
        assertFalse(nodes.stream().anyMatch(n -> n.text().startsWith("项的情形处理")));
        DocumentNode item1 = nodes.stream().filter(n -> "（一）".equals(n.marker())).findFirst().orElseThrow();
        assertEquals(2, item1.edges().stream()
                .filter(e -> DocumentEdge.REFERENCE.equals(e.edgeType())).count());
        assertTrue(item1.text().contains("不足3个的"));
        assertInvariant(c, nodes);
    }

    @Test
    void separatesTrailingFilingParagraphFromLastNumberedItem() {
        ClauseText c = clause(313, "第十一条", """
                （二）单位可以选择以下任一方式作为公开招租底价的确定依据：
                1.深圳市房屋租赁指导价；
                2.评估方式确定的出租底价；
                3.上一轮合同的租金价格。
                采取评估方式确定出租底价的，评估报告应报财政部门备案。
                """);
        List<DocumentNode> nodes = parser.parse(c);

        assertEquals(5, nodes.size());
        assertEquals(List.of("1.", "2.", "3."),
                nodes.stream().filter(n -> DocumentNode.SUBITEM.equals(n.nodeType()))
                        .map(DocumentNode::marker).toList());
        DocumentNode item3 = nodes.stream().filter(n -> "3.".equals(n.marker())).findFirst().orElseThrow();
        assertFalse(item3.text().contains("备案"));
        assertTrue(nodes.stream().anyMatch(n -> n.nodeType().equals(DocumentNode.PARAGRAPH)
                && n.text().contains("评估报告应报财政部门备案")));
        assertInvariant(c, nodes);
    }

    @Test
    void keepsOriginalNumberingWhenSourceStartsAtTwo() {
        ClauseText c = clause(347, "第七条", """
                公司通过公共资源交易平台出租集体资产，应当编制招租方案。主要内容包括但不限于：
                集体资产概况、权属、用途、业态要求和抵押、质押等情况；
                （二）承租人的资格条件；
                （三）交易条件；
                （四）招租底价和租金收取方式；
                """);
        List<DocumentNode> nodes = parser.parse(c);

        assertEquals(List.of("（二）", "（三）", "（四）"),
                nodes.stream().filter(n -> DocumentNode.ITEM.equals(n.nodeType()))
                        .map(DocumentNode::marker).toList());
        assertInvariant(c, nodes);
    }

    @Test
    void parses16Article12WithSectionsAndTailProhibition() {
        ClauseText c = new ClauseText(16L, 314L, "16:第12条:1", "第十二条", """
                非公开招租
                （一）以下情形可以采取非公开招租的方式：
                1.涉及国计民生、文物保护、公共安全、公共卫生或社会秩序等特殊要求或具有公益性的物业出租；
                2.同一层级行政事业单位之间的物业出租；
                3.党政机关将本机关物业出租给下属单位的；
                4.出租期限在6个月以内（含6个月）的临时物业出租；
                5.涉密或侦查工作需要的物业出租；
                6.其他经市政府同意的特殊物业出租。
                单位不得故意拆分租期，以规避公开招租。
                （二）非公开招租的物业出租价格，由单位按照相关资产评估管理规定进行评估。
                非公开招租的物业出租价格不得低于评估价。
                （三）经审批采用非公开招租的物业，应在合同中明确承租人不得转租。
                （四）因公益性采取非公开招租的物业，单位应在合同中量化具体公益内容。
                """);
        List<DocumentNode> nodes = parser.parse(c);

        assertTrue(nodes.stream().anyMatch(n -> "（一）".equals(n.marker())));
        assertTrue(nodes.stream().anyMatch(n -> "（四）".equals(n.marker())));
        assertTrue(nodes.stream().anyMatch(n -> n.text().contains("不得故意拆分租期")));
        assertFalse(nodes.stream().anyMatch(n -> n.text().startsWith("项、第")));
        assertInvariant(c, nodes);
    }
}
