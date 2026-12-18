package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.domain.Policy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 字号在场匹配：任一方命中、多命中并集、排除、双向包含。样例均为虚构企业名。 */
class InstitutionScopeResolverTest {

    private final InstitutionScopeResolver resolver = new InstitutionScopeResolver();

    private static Policy institution(long id, String name, String ownerCompany, String key) {
        Policy p = new Policy();
        p.setId(id);
        p.setTitle(name);
        p.setOwnerCompany(ownerCompany);
        p.setOwnerCompanyKey(key);
        return p;
    }

    @Test
    void anyPartyMatchPutsPolicyInScope() {
        Policy a = institution(7L, "海城市云溪股份有限公司物业租赁管理制度", "海城市云溪股份有限公司", "云溪");
        Policy b = institution(9L, "南山建设有限公司物业管理制度", "南山建设有限公司", "南山建设");
        InstitutionScopeResolver.Result result = resolver.resolve(
                List.of(a, b),
                List.of("海城市云溪股份有限公司", "青竹贸易有限公司", ""),
                List.of("LESSOR", "LESSEE", "THIRD"));
        assertEquals(List.of(7L), result.policyIds());
        assertEquals(1, result.hits().size());
        InstitutionScopeResolver.Hit hit = result.hits().get(0);
        assertEquals(7L, hit.policyId());
        assertEquals("海城市云溪股份有限公司", hit.matchedParty());
        assertEquals("LESSOR", hit.matchedPartyRole());
        assertEquals("云溪", hit.ownerCompanyKey());
    }

    @Test
    void multipleHitsUnion() {
        Policy a = institution(7L, "云溪股份有限公司物业租赁管理制度", "云溪股份有限公司", "云溪");
        Policy b = institution(9L, "青竹贸易有限公司资产管理制度", "青竹贸易有限公司", "青竹");
        InstitutionScopeResolver.Result result = resolver.resolve(
                List.of(a, b),
                List.of("云溪股份有限公司", "青竹贸易有限公司"),
                List.of("LESSOR", "LESSOR"));
        assertEquals(List.of(7L, 9L), result.policyIds());
        assertEquals(2, result.hits().size());
    }

    @Test
    void lesseeOrThirdPartyNeverTriggersInstitutionPolicy() {
        Policy a = institution(7L, "云溪股份有限公司物业租赁管理制度", "云溪股份有限公司", "云溪");
        InstitutionScopeResolver.Result lessee = resolver.resolve(
                List.of(a), List.of("云溪股份有限公司"), List.of("LESSEE"));
        assertTrue(lessee.policyIds().isEmpty());
        assertTrue(lessee.hits().isEmpty());
        InstitutionScopeResolver.Result third = resolver.resolve(
                List.of(a), List.of("云溪股份有限公司"), List.of("THIRD"));
        assertTrue(third.policyIds().isEmpty());
        InstitutionScopeResolver.Result missingRole = resolver.resolve(
                List.of(a), List.of("云溪股份有限公司"), List.of());
        assertTrue(missingRole.policyIds().isEmpty());
        InstitutionScopeResolver.Result blankRole = resolver.resolve(
                List.of(a), List.of("云溪股份有限公司"), java.util.Arrays.asList((String) null));
        assertTrue(blankRole.policyIds().isEmpty());
    }

    @Test
    void unmatchedInstitutionIsExcluded() {
        Policy a = institution(7L, "云溪股份有限公司物业租赁管理制度", "云溪股份有限公司", "云溪");
        InstitutionScopeResolver.Result result = resolver.resolve(
                List.of(a), List.of("青竹贸易有限公司"), List.of("LESSOR"));
        assertTrue(result.policyIds().isEmpty());
        assertTrue(result.hits().isEmpty());
    }

    @Test
    void bidirectionalKeyContainment() {
        Policy a = institution(7L, "云溪股份有限公司物业租赁管理制度", "云溪股份有限公司", "云溪");
        // 当事人字号比政策归属字号长（“云溪投资”⊃“云溪”）
        InstitutionScopeResolver.Result longer = resolver.resolve(
                List.of(a), List.of("云溪投资有限公司"), List.of("LESSOR"));
        assertEquals(List.of(7L), longer.policyIds());
        // 同一字号作为承租方不触达企业制度
        InstitutionScopeResolver.Result lessee = resolver.resolve(
                List.of(a), List.of("云溪投资有限公司"), List.of("LESSEE"));
        assertTrue(lessee.policyIds().isEmpty());
        // 当事人字号比政策归属字号短也命中（由核心提取补齐）
        InstitutionScopeResolver.Result shorter = resolver.resolve(
                List.of(a), List.of("海城市云溪股份有限公司"), List.of("LESSOR"));
        assertEquals(List.of(7L), shorter.policyIds());
    }

    @Test
    void noPartiesOrNoKeyPoliciesGiveEmpty() {
        Policy a = institution(7L, "云溪股份有限公司物业租赁管理制度", "云溪股份有限公司", "云溪");
        assertTrue(resolver.resolve(List.of(a), List.of(), List.of()).policyIds().isEmpty());
        assertTrue(resolver.resolve(List.of(), List.of("云溪股份有限公司"), List.of("LESSOR")).policyIds().isEmpty());
        Policy noKey = institution(8L, "某制度", null, null);
        assertTrue(resolver.resolve(List.of(noKey), List.of("云溪股份有限公司"), List.of("LESSOR")).policyIds().isEmpty());
        assertTrue(resolver.resolve(null, List.of("云溪股份有限公司"), List.of("LESSOR")).policyIds().isEmpty());
    }
}
