package com.pcmvp.agent.retrieval;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 检索调试入口：E2/E3/E5/E6 实验时看通道结果、融合、rerank 与 gate_reason。
 * <p>仅内网运维使用；不返回正文之外的敏感字段，也不写会话。
 */
@RestController
@RequestMapping("/api/search")
public class SearchDebugController {

    private final HybridRecallService hybrid;

    public SearchDebugController(HybridRecallService hybrid) {
        this.hybrid = hybrid;
    }

    @GetMapping("/explain")
    public Map<String, Object> explain(
            @RequestHeader(value = "X-User-Id", required = false) Long userId,
            @RequestParam String q) {
        long uid = userId == null ? 1L : userId;
        HybridRecallService.HybridResult r = hybrid.recall(uid, q);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", q);
        out.put("retrievalMode", r.retrievalMode());
        out.put("libraryCount", r.libraryCount());
        out.put("policyCount", r.policyCount());
        out.put("candidateCount", r.candidateCount());
        out.put("topScore", r.topScore());
        out.put("gateReason", r.gateReason());
        out.put("hits", r.hits());
        return out;
    }
}
