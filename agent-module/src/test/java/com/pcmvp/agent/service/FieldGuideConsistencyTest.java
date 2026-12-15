package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 字段指南 ↔ 场景白名单 ↔ 取值域的一致性护栏：三处各自维护时必然漂移
 * （历史实证：指南承诺 INST_PUBLIC 而校验拒绝、白名单含指南从未介绍的死字段）。
 * 本测试固化：指南介绍的字段集合必须与 fieldsFor 完全一致，示例键名必须是
 * itemRef（解析端只认 itemRef），指南承诺的取值必须能通过 dslRejectReason。
 */
class FieldGuideConsistencyTest {

    /** 指南行形如 {@code "- field_a/field_b：说明"}，斜杠分隔多个字段。 */
    private static final Pattern FIELD_LINE = Pattern.compile("^- ([a-z0-9_/]+)：", Pattern.MULTILINE);

    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"),
            new FieldGuideRegistry("classpath:field-guide.yml"));

    private String guide(String scenario) {
        StringBuilder sb = new StringBuilder();
        service.appendFieldGuide(sb, scenario);
        return sb.toString();
    }

    private Set<String> guideFields(String scenario) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = FIELD_LINE.matcher(guide(scenario));
        while (m.find()) {
            for (String name : m.group(1).split("/")) {
                assertTrue(name.matches("[a-z0-9_]+"), "指南出现非法字段名：" + name);
                out.add(name);
            }
        }
        assertTrue(!out.isEmpty(), "指南解析不到任何字段");
        return out;
    }

    @Test
    void leaseGuideFieldsExactlyMatchWhitelist() {
        assertEquals(service.fieldsFor("lease"), guideFields("lease"));
    }

    @Test
    void guaranteeGuideFieldsExactlyMatchWhitelist() {
        assertEquals(service.fieldsFor("guarantee"), guideFields("guarantee"));
    }

    @Test
    void assetGuideFieldsExactlyMatchWhitelist() {
        assertEquals(service.fieldsFor("asset"), guideFields("asset"));
    }

    @Test
    void guideExamplesUseItemRefNotClauseRef() {
        for (String scenario : new String[]{"lease", "guarantee", "asset"}) {
            String text = guide(scenario);
            if (!text.contains("示例：")) {
                continue; // guarantee 域暂无示例，只约束已有示例的域
            }
            assertTrue(text.contains("\"itemRef\""), scenario + " 示例必须用 itemRef");
            assertFalse(text.contains("clauseRef"),
                    scenario + " 示例不得出现 clauseRef——解析端只读 itemRef，写了会被整条丢弃");
        }
    }

    @Test
    void entityTypeOnlyValidInSpecialSubjectApprovalShape() throws Exception {
        // 2026-12-15 定案：entity_type 仅用于特殊主体审批义务形状（与审批字段族同现）；
        // 一般主体范围限定由政策适用范围承载，裸 entity_type 条件由 dslRejectReason 拦截落 gap。
        String bare = "[{\"field\":\"entity_type\",\"op\":\"eq\",\"value\":\"INST_PUBLIC\"}]";
        assertTrue(service.dslRejectReason(om().readTree(bare), "lease", null, null).contains("entity_type"),
                "裸 entity_type 条件必须拦截");
        String approvalShape = "[{\"field\":\"entity_type\",\"op\":\"eq\",\"value\":\"INST_PUBLIC\"},"
                + "{\"field\":\"investor_approval_no\",\"op\":\"eq\",\"value\":\"\"}]";
        assertNull(service.dslRejectReason(om().readTree(approvalShape), "lease", null, null),
                "指南承诺 INST_PUBLIC（政策16十五条（二）6：不含参公管理事业单位），特殊主体形状下校验必须放行");
    }

    @Test
    void pricingModeIsNotAFieldAnywhere() throws Exception {
        String dsl = "[{\"field\":\"pricing_mode\",\"op\":\"eq\",\"value\":\"COMPETITIVE\"}]";
        assertEquals("字段不在场景白名单：pricing_mode",
                service.dslRejectReason(om().readTree(dsl), "lease", null, null));
    }

    private ObjectMapper om() {
        return new ObjectMapper();
    }
}
