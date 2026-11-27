package com.pcmvp.policy.dedup;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.PolicyMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 入库去重：
 * <ul>
 *   <li>L1 归一化正文 SHA-256 完全一致 → 硬拦</li>
 *   <li>L2 SimHash 相似度 ≥ 0.90 → 提示并要求填写原因</li>
 *   <li>L3 同库同文号 → 提示并要求填写原因</li>
 * </ul>
 * <p>范围是全局的，和文件字节去重保持一致：同一部法规不应在两个子库各存一份。
 */
@Service
public class PolicyDedupService {

    private static final Logger log = LoggerFactory.getLogger(PolicyDedupService.class);

    /** L2 提示阈值：低于该值不打扰用户。 */
    static final double SIMILAR_THRESHOLD = 0.90;
    /** 正文太短时 SimHash 噪声大，不做近似判断，只做精确判断。 */
    static final int MIN_SIMILAR_CHARS = 20;
    private static final int MAX_SIMILAR = 5;
    private static final int MAX_POOL = 50;

    private final PolicyMapper policyMapper;

    public PolicyDedupService(PolicyMapper policyMapper) {
        this.policyMapper = policyMapper;
    }

    /**
     * @param excludePolicyId 更新场景排除自身；新建时传 null
     */
    public DedupCheck check(String text, String docNo, Long libraryId, Long excludePolicyId) {
        String normalized = ContentFingerprint.normalize(text);
        if (normalized.isEmpty()) {
            return DedupCheck.empty();
        }
        String hash = ContentFingerprint.sha256(normalized);
        long simhash = ContentFingerprint.simhash(normalized);

        DedupCandidate exact = findExact(hash, excludePolicyId);
        // 已经命中 L1 时不再给近似候选：同一篇正文会同时出现在 similar 里，前端提示会自相矛盾
        List<DedupCandidate> similar = exact != null ? List.of()
                : findSimilar(normalized, simhash, excludePolicyId);
        List<DedupCandidate> sameDocNo = findSameDocNo(docNo, libraryId, excludePolicyId);
        return new DedupCheck(exact, similar, sameDocNo);
    }

    /** 写入/重建政策前计算指纹；空正文保持 null，便于区分“没算过”和“空文档”。 */
    public void fillFingerprint(Policy p) {
        String normalized = ContentFingerprint.normalize(p.getSourceText());
        if (normalized.isEmpty()) {
            p.setContentHash(null);
            p.setContentSimhash(null);
            return;
        }
        p.setContentHash(ContentFingerprint.sha256(normalized));
        p.setContentSimhash(ContentFingerprint.simhash(normalized));
    }

    /** 回填存量政策指纹：启动时自动执行一次，也可以手动触发。 */
    public Map<String, Object> backfill(boolean dryRun) {
        List<Policy> rows = policyMapper.selectList(new LambdaQueryWrapper<Policy>()
                .isNotNull(Policy::getSourceText)
                .and(w -> w.isNull(Policy::getContentHash).or().isNull(Policy::getContentSimhash)));
        int updated = 0;
        int skipped = 0;
        for (Policy p : rows) {
            String normalized = ContentFingerprint.normalize(p.getSourceText());
            if (normalized.isEmpty()) {
                skipped++;
                continue;
            }
            if (!dryRun) {
                policyMapper.updateFingerprint(p.getId(),
                        ContentFingerprint.sha256(normalized), ContentFingerprint.simhash(normalized));
            }
            updated++;
        }
        if (!dryRun && updated > 0) {
            log.info("policy dedup fingerprints backfilled updated={} skipped={}", updated, skipped);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", rows.size());
        out.put("updated", updated);
        out.put("skipped", skipped);
        out.put("dryRun", dryRun);
        return out;
    }

    private DedupCandidate findExact(String hash, Long excludePolicyId) {
        List<Policy> rows = policyMapper.selectList(new LambdaQueryWrapper<Policy>()
                .eq(Policy::getContentHash, hash)
                .ne(excludePolicyId != null, Policy::getId, excludePolicyId)
                .orderByDesc(Policy::getId)
                .last("LIMIT 3"));
        return rows.isEmpty() ? null : DedupCandidate.of(rows.get(0), null);
    }

    private List<DedupCandidate> findSimilar(String normalized, long simhash, Long excludePolicyId) {
        int len = normalized.length();
        if (len < MIN_SIMILAR_CHARS) {
            return List.of();
        }
        int slack = Math.max(300, len / 5);
        List<Policy> pool = policyMapper.selectList(new LambdaQueryWrapper<Policy>()
                .isNotNull(Policy::getSourceText)
                .ne(excludePolicyId != null, Policy::getId, excludePolicyId)
                .apply("CHAR_LENGTH(source_text) BETWEEN {0} AND {1}",
                        Math.max(0, len - slack), len + slack)
                .orderByDesc(Policy::getId)
                .last("LIMIT " + MAX_POOL));

        List<DedupCandidate> out = new ArrayList<>();
        for (Policy p : pool) {
            Long candidateSim = p.getContentSimhash();
            if (candidateSim == null) {
                // 存量数据未回填时的兜底：算一次并顺手写回，下次直接比较
                String other = ContentFingerprint.normalize(p.getSourceText());
                if (other.isEmpty()) {
                    continue;
                }
                candidateSim = ContentFingerprint.simhash(other);
                try {
                    policyMapper.updateFingerprint(p.getId(),
                            ContentFingerprint.sha256(other), candidateSim);
                } catch (RuntimeException e) {
                    log.debug("lazy fingerprint update skipped policyId={} reason={}", p.getId(), e.getMessage());
                }
            }
            double score = ContentFingerprint.similarity(simhash, candidateSim);
            if (score >= SIMILAR_THRESHOLD) {
                out.add(DedupCandidate.of(p, Math.round(score * 10000.0) / 10000.0));
            }
        }
        out.sort(Comparator.comparingDouble(DedupCandidate::similarity).reversed());
        return out.size() <= MAX_SIMILAR ? out : out.subList(0, MAX_SIMILAR);
    }

    private List<DedupCandidate> findSameDocNo(String docNo, Long libraryId, Long excludePolicyId) {
        if (docNo == null || docNo.isBlank()) {
            return List.of();
        }
        List<Policy> rows = policyMapper.selectList(new LambdaQueryWrapper<Policy>()
                .eq(Policy::getDocNo, docNo.trim())
                .eq(libraryId != null, Policy::getLibraryId, libraryId)
                .ne(excludePolicyId != null, Policy::getId, excludePolicyId)
                .orderByDesc(Policy::getId)
                .last("LIMIT 5"));
        List<DedupCandidate> out = new ArrayList<>();
        for (Policy p : rows) {
            out.add(DedupCandidate.of(p, null));
        }
        return out;
    }
}
