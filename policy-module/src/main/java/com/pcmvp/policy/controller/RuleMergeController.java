package com.pcmvp.policy.controller;

import com.pcmvp.policy.service.RuleMergeRequest;
import com.pcmvp.policy.service.RuleMergeService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** 规则合并预览与执行。类型和严格度全部由规则/政策元数据自动判断。 */
@RestController
@RequestMapping("/api/rules")
public class RuleMergeController {

    private final RuleMergeService merge;

    public RuleMergeController(RuleMergeService merge) {
        this.merge = merge;
    }

    @GetMapping("/merge-preview")
    public List<Map<String, Object>> preview(@RequestParam String scenario) {
        return merge.preview(scenario);
    }

    @PostMapping("/merge-apply")
    public Map<String, Object> apply(@RequestBody RuleMergeRequest request) {
        return merge.apply(request);
    }
}
