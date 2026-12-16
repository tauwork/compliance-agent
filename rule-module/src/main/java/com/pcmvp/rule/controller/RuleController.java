package com.pcmvp.rule.controller;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.model.MaterialChecklistItem;
import com.pcmvp.rule.service.MaterialChecklistService;
import com.pcmvp.rule.service.RuleReviewService;
import com.pcmvp.rule.service.RuleService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/rules")
public class RuleController {

    private final RuleService service;
    private final RuleReviewService reviews;
    private final MaterialChecklistService checklist;
    private final com.pcmvp.rule.service.DecisionViewCatalog catalog;

    public RuleController(RuleService service, RuleReviewService reviews, MaterialChecklistService checklist,
                          com.pcmvp.rule.service.DecisionViewCatalog catalog) {
        this.service = service;
        this.reviews = reviews;
        this.checklist = checklist;
        this.catalog = catalog;
    }

    /** 判定点目录（纯域词汇）：审批归点下拉的选项来源。 */
    @GetMapping("/decision-points")
    public Map<String, Object> decisionPoints() {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("points", catalog.points());
        out.put("roles", catalog.roles());
        return out;
    }

    /** 申报材料核对模板：聚合 published（可选含 draft）规则 dsl 中 declaration_material 的材料行。 */
    @GetMapping("/material-checklist")
    public List<MaterialChecklistItem> materialChecklist(@RequestParam String scenario,
                                                         @RequestParam(defaultValue = "false") boolean includeDrafts,
                                                         @RequestParam(required = false) String leaseSegment) {
        return checklist.materialChecklist(scenario, includeDrafts, leaseSegment);
    }

    @GetMapping("/tree")
    public List<Map<String, Object>> tree() {
        return service.tree();
    }

    @PostMapping("/categories")
    public com.pcmvp.rule.domain.RuleCategory createCategory(@RequestBody Map<String, String> body) {
        return service.createCategory(body.get("name"));
    }

    @PutMapping("/categories/{id}")
    public com.pcmvp.rule.domain.RuleCategory renameCategory(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return service.renameCategory(id, body.get("name"));
    }

    @DeleteMapping("/categories/{id}")
    public void deleteCategory(@PathVariable Long id) {
        service.deleteCategory(id);
    }

    @PostMapping("/sets")
    public com.pcmvp.rule.domain.RuleSet createSet(@RequestBody Map<String, Object> body) {
        Object categoryId = body.get("categoryId");
        Long id = categoryId == null ? null : Long.valueOf(categoryId.toString());
        Object description = body.get("description");
        Object groupCode = body.get("groupCode");
        Object leaseSegment = body.get("leaseSegment");
        return service.createSet(id, (String) body.get("name"),
                description == null ? null : description.toString(),
                groupCode == null ? null : groupCode.toString(),
                leaseSegment == null ? null : leaseSegment.toString());
    }

    @PutMapping("/{id}/set")
    public Rule assign(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Object setId = body.get("setId");
        return service.assign(id, setId == null ? null : Long.valueOf(setId.toString()));
    }

    @GetMapping
    public List<Rule> list(@RequestParam(required = false) String status) {
        return service.list(status);
    }

    @GetMapping("/{id}")
    public Rule get(@PathVariable Long id) {
        return service.get(id);
    }

    /** 规则出处：政策、章节、条款、页码、原文引用。 */
    @GetMapping("/{id}/source")
    public List<com.pcmvp.rule.domain.RuleSource> source(@PathVariable Long id) {
        return service.sources(id);
    }

    @PostMapping
    public Rule create(@RequestBody Rule rule) {
        return service.create(rule);
    }

    @PutMapping("/{id}")
    public Rule update(@PathVariable Long id, @RequestBody Rule rule) {
        return service.update(id, rule);
    }

    @DeleteMapping("/{id}")
    public void remove(@PathVariable Long id) {
        service.remove(id);
    }

    @PutMapping("/{id}/toggle")
    public Rule toggle(@PathVariable Long id) {
        return service.toggle(id);
    }

    /** 状态流转：action = trial / publish / reject / draft（已发布退回草稿并重新进入待审核）；发布受目录约束的场景须带 decisionPoint。 */
    @PostMapping("/{id}/transition")
    public Rule transition(@PathVariable Long id, @RequestParam String action,
                           @RequestBody(required = false) Map<String, String> body) {
        if ("draft".equals(action)) {
            return reviews.withdrawToDraft(id);
        }
        return service.transition(id, action,
                body == null ? null : body.get("decisionPoint"),
                body == null ? null : body.get("decisionRole"));
    }

    @GetMapping("/reviews")
    public List<Map<String, Object>> reviews(@RequestParam(required = false) Long policyId,
                                             @RequestParam(defaultValue = "pending") String status) {
        return reviews.list(policyId, status);
    }

    @PostMapping("/reviews/{id}/resolve")
    public void resolveReview(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Object target = body.get("targetRuleId");
        Long targetRuleId = target == null || String.valueOf(target).isBlank()
                ? null : Long.valueOf(String.valueOf(target));
        reviews.resolve(id, string(body.get("resolution")), string(body.get("decisionPoint")),
                string(body.get("decisionRole")), targetRuleId);
    }

    /** 审核阶段合并同批草稿：保留一条仍待审核，其余并入保留项并关闭待办。 */
    @PostMapping("/reviews/merge-drafts")
    public Map<String, Object> mergeDraftReviews(@RequestBody Map<String, Object> body) {
        Object keeper = body.get("keeperRuleId");
        Long keeperRuleId = keeper == null ? null : Long.valueOf(String.valueOf(keeper));
        List<Long> absorbed = new java.util.ArrayList<>();
        Object raw = body.get("absorbedRuleIds");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) absorbed.add(Long.valueOf(String.valueOf(item)));
            }
        }
        return reviews.mergeDrafts(keeperRuleId, absorbed);
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
