package com.pcmvp.policy.dedup;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次去重检查的结果。
 * <p>exact = L1 命中，必须硬拦；similar / docNoMatches = L2/L3，允许填写原因后强制入库。
 */
public class DedupCheck {

    private final DedupCandidate exact;
    private final List<DedupCandidate> similar;
    private final List<DedupCandidate> docNoMatches;

    public DedupCheck(DedupCandidate exact, List<DedupCandidate> similar,
                      List<DedupCandidate> docNoMatches) {
        this.exact = exact;
        this.similar = similar == null ? List.of() : similar;
        this.docNoMatches = docNoMatches == null ? List.of() : docNoMatches;
    }

    public static DedupCheck empty() {
        return new DedupCheck(null, List.of(), List.of());
    }

    public DedupCandidate exact() {
        return exact;
    }

    public List<DedupCandidate> similar() {
        return similar;
    }

    public List<DedupCandidate> docNoMatches() {
        return docNoMatches;
    }

    /** L1：正文完全一致，硬拦。 */
    public boolean blocked() {
        return exact != null;
    }

    /** L2/L3：需要用户确认原因才能继续。 */
    public boolean needsAck() {
        return exact == null && (!similar.isEmpty() || !docNoMatches.isEmpty());
    }

    public List<Long> candidateIds() {
        List<Long> ids = new ArrayList<>();
        for (DedupCandidate c : similar) {
            ids.add(c.policyId());
        }
        for (DedupCandidate c : docNoMatches) {
            if (!ids.contains(c.policyId())) {
                ids.add(c.policyId());
            }
        }
        return ids;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("exact", exact == null ? null : exact.toMap());
        List<Map<String, Object>> sim = new ArrayList<>();
        for (DedupCandidate c : similar) {
            sim.add(c.toMap());
        }
        List<Map<String, Object>> sameDocNo = new ArrayList<>();
        for (DedupCandidate c : docNoMatches) {
            sameDocNo.add(c.toMap());
        }
        m.put("similar", sim);
        m.put("docNoMatches", sameDocNo);
        return m;
    }
}
