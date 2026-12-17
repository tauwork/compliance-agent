package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 单一来源与直接协议被写进同一条 in 时，按方式拆开，各自带对应合法性字段。
 */
class TradeMethodBundleSplitTest {

    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    @Test
    void bundledLowMethodsSplitAndPassGuardrail() throws Exception {
        String dsl = "[{\"field\":\"bidder_count\",\"op\":\"gte\",\"value\":3},"
                + "{\"field\":\"lease_trade_method\",\"op\":\"in\",\"value\":[\"SINGLE_SOURCE_NEGOTIATION\",\"DIRECT_AGREEMENT\"]},"
                + "{\"field\":\"single_source_lawfulness\",\"op\":\"eq\",\"value\":\"UNVERIFIED\"}]";
        List<JsonNode> parts = service.splitBundledLowTradeMethods(om.readTree(dsl));
        assertEquals(2, parts.size());
        Clause clause = new Clause();
        clause.setContent("产生3个以上符合条件的意向承租人的，可以采用公开招标、竞价或者竞争性谈判方式；");
        String single = parts.get(0).toString();
        String direct = parts.get(1).toString();
        assertTrue(single.contains("SINGLE_SOURCE_NEGOTIATION"));
        assertTrue(single.contains("single_source_lawfulness"));
        assertTrue(!single.contains("DIRECT_AGREEMENT"));
        assertTrue(direct.contains("DIRECT_AGREEMENT"));
        assertTrue(direct.contains("direct_agreement_lawfulness"));
        assertTrue(direct.contains("UNVERIFIED"));
        assertTrue(!direct.contains("single_source_lawfulness"));
        assertNull(service.dslRejectReason(parts.get(0), "lease", "人数不少于3个却采用单一来源谈判", clause));
        assertNull(service.dslRejectReason(parts.get(1), "lease", "人数不少于3个却采用直接协议", clause));
        assertEquals("3个以上意向承租人采用未允许的交易方式（单一来源谈判）",
                DecomposeService.tradeMethodRuleName("3个以上意向承租人采用未允许的交易方式", parts.get(0)));
    }

    @Test
    void singleMethodIsNotSplit() throws Exception {
        String dsl = "[{\"field\":\"bidder_count\",\"op\":\"eq\",\"value\":1},"
                + "{\"field\":\"lease_trade_method\",\"op\":\"eq\",\"value\":\"SINGLE_SOURCE_NEGOTIATION\"},"
                + "{\"field\":\"single_source_lawfulness\",\"op\":\"eq\",\"value\":\"UNVERIFIED\"}]";
        assertNull(service.splitBundledLowTradeMethods(om.readTree(dsl)));
    }
}
