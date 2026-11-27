package com.pcmvp.policy.dedup;

import com.pcmvp.policy.domain.Policy;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 去重候选：只暴露判定需要的字段，不把整篇 sourceText 传给前端。 */
public record DedupCandidate(Long policyId, String policyTitle, String docNo, String issuer,
                             Long libraryId, String sourceType, LocalDateTime createdAt,
                             Double similarity) {

    public static DedupCandidate of(Policy p, Double similarity) {
        return new DedupCandidate(p.getId(), p.getTitle(), p.getDocNo(), p.getIssuer(),
                p.getLibraryId(), p.getSourceType(), p.getCreatedAt(), similarity);
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policyId", policyId);
        m.put("policyTitle", policyTitle);
        m.put("docNo", docNo);
        m.put("issuer", issuer);
        m.put("libraryId", libraryId);
        m.put("sourceType", sourceType);
        m.put("createdAt", createdAt);
        if (similarity != null) {
            m.put("similarity", similarity);
        }
        return m;
    }

    public boolean samePolicy(Long id) {
        return Objects.equals(policyId, id);
    }
}
