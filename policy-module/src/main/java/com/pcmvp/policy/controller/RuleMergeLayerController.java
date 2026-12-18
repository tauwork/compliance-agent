package com.pcmvp.policy.controller;

import com.pcmvp.policy.service.RuleLayerRelationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 规则治理：公共基线对照与“宽于公共底线”标注（只读）。 */
@RestController
@RequestMapping("/api/rule-merge")
public class RuleMergeLayerController {

    private final RuleLayerRelationService layerRelations;

    public RuleMergeLayerController(RuleLayerRelationService layerRelations) {
        this.layerRelations = layerRelations;
    }

    @GetMapping("/layer-relation")
    public Map<String, Object> layerRelation(@RequestParam Long ruleId) {
        return layerRelations.relationOf(ruleId);
    }
}
