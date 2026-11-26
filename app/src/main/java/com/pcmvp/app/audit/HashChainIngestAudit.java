package com.pcmvp.app.audit;

import com.pcmvp.audit.service.HashChainService;
import com.pcmvp.policy.ingest.IngestAudit;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 摄取事件写入哈希链。
 * <p>为什么放在 app 模块：audit-module 依赖 policy-module，若 policy-module 反向依赖 audit-module 会成环。
 * 所以在 policy-module 定义 IngestAudit 接口，由装配层（app）提供实现。
 */
@Component
public class HashChainIngestAudit implements IngestAudit {

    private final HashChainService chain;

    public HashChainIngestAudit(HashChainService chain) {
        this.chain = chain;
    }

    @Override
    public void record(String action, Long fileId, Map<String, Object> payload) {
        Map<String, Object> safe = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        safe.values().removeIf(java.util.Objects::isNull);
        chain.append("POLICY-FILE-" + fileId, "POLICY_INGEST", action, String.valueOf(fileId), safe);
    }
}
