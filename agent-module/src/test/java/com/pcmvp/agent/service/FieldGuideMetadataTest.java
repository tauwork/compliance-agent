package com.pcmvp.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** field-guide 元数据扩展：type/unknownValue/values 解析与兼容推断；新字段白名单与 in 取值域校验。 */
class FieldGuideMetadataTest {

    private final FieldGuideRegistry registry = new FieldGuideRegistry("classpath:field-guide.yml");
    private final ObjectMapper om = new ObjectMapper();
    private final DecomposeService service = new DecomposeService(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, new SemanticLexiconRegistry("classpath:semantic-roles.yml"), registry);

    @Test
    void newFieldsMetadataResolved() {
        FieldGuide.FieldEntry renewal = registry.fieldDef("is_renewal");
        assertEquals("bool", renewal.resolvedType());
        FieldGuide.FieldEntry area = registry.fieldDef("original_lease_area_sqm");
        assertEquals("number", area.resolvedType());
        assertTrue(area.isThresholdGuard());
        FieldGuide.FieldEntry term = registry.fieldDef("original_lease_term_months");
        assertEquals("number", term.resolvedType());
        FieldGuide.FieldEntry rentFree = registry.fieldDef("has_rent_free_clause");
        assertEquals("bool", rentFree.resolvedType());
        FieldGuide.FieldEntry status = registry.fieldDef("third_party_assessment_status");
        assertEquals("enum", status.resolvedType());
        assertEquals("UNVERIFIABLE", status.getUnknownValue());
        assertTrue(status.getValues().contains("QUALIFIED"));
        assertTrue(status.getValues().contains("NOT_PROVIDED"));
        assertTrue(status.getValues().contains("UNQUALIFIED"));
    }

    @Test
    void oldFieldsTypeInferredCompatibly() {
        assertEquals("number", registry.fieldDef("lease_term_months").resolvedType());
        assertEquals("bool", registry.fieldDef("rent_adjust_clause").resolvedType());
        assertEquals("enum", registry.fieldDef("lease_method").resolvedType());
        assertEquals("string", registry.fieldDef("supervisor_approval_no").resolvedType());
        assertNull(registry.fieldDef("not_exists"));
    }

    @Test
    void newFieldsAreInLeaseWhitelist() {
        for (String f : new String[]{"is_renewal", "original_lease_area_sqm",
                "original_lease_term_months", "has_rent_free_clause", "third_party_assessment_status"}) {
            assertTrue(service.fieldsFor("lease").contains(f), f);
        }
    }

    @Test
    void inOperatorValuesAreValidatedAgainstFieldGuide() throws Exception {
        String bad = "[{\"field\":\"third_party_assessment_status\",\"op\":\"in\","
                + "\"value\":[\"NOT_PROVIDED\",\"SELF_MADE\"]}]";
        assertTrue(service.dslRejectReason(om.readTree(bad), "lease", null, null)
                .contains("取值非法：SELF_MADE"));
        String good = "[{\"field\":\"third_party_assessment_status\",\"op\":\"in\","
                + "\"value\":[\"NOT_PROVIDED\",\"UNQUALIFIED\"]}]";
        assertNull(service.dslRejectReason(om.readTree(good), "lease", null, null));
        String badEq = "[{\"field\":\"third_party_assessment_status\",\"op\":\"eq\",\"value\":\"UNKNOWN\"}]";
        assertNotNull(service.dslRejectReason(om.readTree(badEq), "lease", null, null));
    }
}
