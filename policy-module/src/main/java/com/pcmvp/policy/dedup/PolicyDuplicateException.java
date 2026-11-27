package com.pcmvp.policy.dedup;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 入库去重异常：控制器统一转成 409，响应体带 code、message 与 dedup 明细。
 * <p>为什么不用 ResponseStatusException：它无法携带候选人信息，前端只能显示一句“失败”。
 */
public class PolicyDuplicateException extends RuntimeException {

    private final Map<String, Object> body;

    private PolicyDuplicateException(String code, String message, DedupCheck check) {
        super(message);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        m.put("dedup", check.toMap());
        this.body = m;
    }

    /** L1：正文完全一致，必须换一篇或打开已有政策。 */
    public static PolicyDuplicateException exact(DedupCheck check) {
        return new PolicyDuplicateException("POLICY_CONTENT_DUPLICATE", "该正文已入库", check);
    }

    /** L2/L3：相似或同文号，允许填写原因后继续。 */
    public static PolicyDuplicateException needsAck(DedupCheck check) {
        boolean similar = !check.similar().isEmpty();
        return new PolicyDuplicateException(
                similar ? "POLICY_CONTENT_SUSPECT" : "POLICY_DOCNO_EXISTS",
                similar ? "发现内容高度相似的政策，确认不是重复后再入库"
                        : "同一子库已存在相同文号的政策，确认后再入库",
                check);
    }

    public Map<String, Object> body() {
        return body;
    }
}
