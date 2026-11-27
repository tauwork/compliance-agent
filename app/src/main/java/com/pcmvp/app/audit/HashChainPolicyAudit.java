package com.pcmvp.app.audit;

import com.pcmvp.audit.service.HashChainService;
import com.pcmvp.policy.audit.PolicyAudit;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 政策级事件写入哈希链：入库、重复拦截、强制入库原因等。 */
@Component
public class HashChainPolicyAudit implements PolicyAudit {

    private final HashChainService chain;

    public HashChainPolicyAudit(HashChainService chain) {
        this.chain = chain;
    }

    @Override
    public void record(String action, Long policyId, Map<String, Object> payload) {
        Map<String, Object> safe = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        safe.values().removeIf(Objects::isNull);
        chain.append("POLICY-" + policyId, "POLICY", action, String.valueOf(policyId), safe);
    }
}
