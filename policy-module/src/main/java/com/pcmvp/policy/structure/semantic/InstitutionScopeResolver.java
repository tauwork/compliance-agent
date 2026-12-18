package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.owner.CompanyNameParser;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 企业租赁制度在场匹配：仅按合同出租方/签约主体（角色 LESSOR）匹配。
 * 当事人名称按通用解析提取核心字号，与各企业制度政策的 owner_company_key 做双向包含匹配
 * （处理“众冠股份”vs“众冠”）。承租方/第三方不触达企业制度。
 * <p>多制度命中取并集；缺失角色时 fail-closed，不做字号匹配。
 * 扩展点：未来出租方关联关系传导在此加一步“当事人→关联企业→关联企业的制度”，签名不变。
 */
@Component
public class InstitutionScopeResolver {

    /** 命中证据：给判定视图展示用。 */
    public record Hit(long policyId, String policyName, String ownerCompany, String ownerCompanyKey,
                      String matchedParty, String matchedPartyRole) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("policyId", policyId);
            m.put("policyName", policyName);
            m.put("ownerCompany", ownerCompany);
            m.put("ownerCompanyKey", ownerCompanyKey);
            m.put("matchedParty", matchedParty);
            m.put("matchedPartyRole", matchedPartyRole);
            return m;
        }
    }

    /** 在场匹配结果：命中的政策 ID 并集 + 证据列表。 */
    public record Result(List<Long> policyIds, List<Hit> hits) {

        public static Result empty() {
            return new Result(List.of(), List.of());
        }
    }

    /**
     * @param institutionPolicies owner_company_key 非空的企业制度政策
     * @param partyNames          当事人名称（甲方/乙方/丙方，顺序与 partyRoles 平行）
     * @param partyRoles          当事人角色（LESSOR/LESSEE/THIRD），与 partyNames 一一对应
     */
    public Result resolve(List<Policy> institutionPolicies, List<String> partyNames, List<String> partyRoles) {
        if (institutionPolicies == null || institutionPolicies.isEmpty()
                || partyNames == null || partyNames.isEmpty()) {
            return Result.empty();
        }
        List<Long> policyIds = new ArrayList<>();
        List<Hit> hits = new ArrayList<>();
        for (Policy policy : institutionPolicies) {
            String policyKey = normalize(policy.getOwnerCompanyKey());
            if (policyKey == null) {
                continue;
            }
            for (int i = 0; i < partyNames.size(); i++) {
                String role = roleAt(partyRoles, i);
                if (!"LESSOR".equalsIgnoreCase(role)) {
                    continue;
                }
                String party = partyNames.get(i);
                String partyKey = normalize(CompanyNameParser.core(party));
                if (partyKey == null) {
                    continue;
                }
                if (partyKey.contains(policyKey) || policyKey.contains(partyKey)) {
                    if (!policyIds.contains(policy.getId())) {
                        policyIds.add(policy.getId());
                    }
                    hits.add(new Hit(policy.getId(), policy.getTitle(), policy.getOwnerCompany(),
                            policy.getOwnerCompanyKey(), party, role));
                    break;
                }
            }
        }
        return new Result(List.copyOf(policyIds), List.copyOf(hits));
    }

    /** 角色与当事人名称按位置平行；缺失/越界视为无角色，fail-closed。 */
    private static String roleAt(List<String> roles, int index) {
        if (roles == null || index >= roles.size()) {
            return "";
        }
        return roles.get(index) == null ? "" : roles.get(index).trim();
    }

    private static String normalize(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return key.trim().toLowerCase(Locale.ROOT);
    }
}
