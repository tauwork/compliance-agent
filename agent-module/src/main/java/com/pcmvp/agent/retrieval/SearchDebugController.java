package com.pcmvp.agent.retrieval;

import com.pcmvp.policy.search.SearchParams;
import com.pcmvp.policy.search.SearchProperties;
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
    private final SearchProperties searchProps;

    public SearchDebugController(HybridRecallService hybrid, SearchProperties searchProps) {
        this.hybrid = hybrid;
        this.searchProps = searchProps;
    }

    @GetMapping("/explain")
    public Map<String, Object> explain(
            @RequestHeader(value = "X-User-Id", required = false) Long userId,
            @RequestParam String q) {
        long uid = userId == null ? 1L : userId;
        // 运维调试端点用的是"环境默认参数"，所以在这里显式构造并传进去。
        // HybridRecallService 的 2 参 recall 已删除（它会内部偷偷 of(props)，
        // 让"忘了传参"编译通过）；这里保留显式写法，是为了让"这次跑的是环境默认值"
        // 出现在调用点，而不是藏在被调方。
        HybridRecallService.HybridResult r =
                hybrid.recall(uid, q, SearchParams.of(searchProps));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("question", q);
        out.put("retrievalMode", r.retrievalMode());
        // 债务 #4：本端点直接调 HybridRecallService，绕过了 ChatRecallService 的 mode 分流。
        // 现在 retrievalMode 恒以 "hybrid" 开头（modeName() 硬编码前缀），"碰巧"没说谎；
        // 但把 SEARCH_MODE 设成 legacy 之后再来问这个端点，看到 "hybrid:rrf" 只会困惑，
        // 而不会理解"这个端点根本不看 SEARCH_MODE"。所以把这件事写进响应，不留给读者猜。
        // 字段名 forcedPath 与 config_snapshot 的 effectivePath 刻意区分：
        //   一个是"被强制成什么"，一个是"实际走哪条"。
        out.put("forcedPath", "hybrid");
        out.put("modeNote", "本端点直接调用 HybridRecallService，不经过 ChatRecallService 的 mode 分流；"
                + "SEARCH_MODE 取任何值都不影响返回，retrievalMode 恒为 hybrid 系列。"
                + "该端点的数据不得写入任何 E 基线。");
        out.put("libraryCount", r.libraryCount());
        out.put("policyCount", r.policyCount());
        out.put("candidateCount", r.candidateCount());
        out.put("topScore", r.topScore());
        out.put("gateReason", r.gateReason());
        out.put("hits", r.hits());
        return out;
    }
}
