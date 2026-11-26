package com.pcmvp.policy.ingest;

import java.util.Map;

/**
 * 摄取事件留痕出口。
 * <p>放在 policy-module 定义接口、由 app 模块用 HashChainService 实现：
 * audit-module 依赖 policy-module，反向依赖会成环，只能这样解耦。
 */
public interface IngestAudit {

    void record(String action, Long fileId, Map<String, Object> payload);
}
