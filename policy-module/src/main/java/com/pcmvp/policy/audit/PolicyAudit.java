package com.pcmvp.policy.audit;

import java.util.Map;

/**
 * 政策级审计出口。
 * <p>与 {@link com.pcmvp.policy.ingest.IngestAudit} 一样，接口放在 policy-module、
 * 由 app 模块用 HashChainService 实现，避免 policy-module 反向依赖 audit-module 成环。
 */
public interface PolicyAudit {

    void record(String action, Long policyId, Map<String, Object> payload);
}
