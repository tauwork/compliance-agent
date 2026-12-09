package com.pcmvp.rule.controller;

import com.pcmvp.rule.domain.Rule;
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

    public RuleController(RuleService service, RuleReviewService reviews) {
        this.service = service;
        this.reviews = reviews;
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
        return service.createSet(id, (String) body.get("name"), description == null ? null : description.toString());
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

    /** 草稿状态流转：action = trial / publish / reject */
    @PostMapping("/{id}/transition")
    public Rule transition(@PathVariable Long id, @RequestParam String action) {
        return service.transition(id, action);
    }

    @GetMapping("/reviews")
    public List<Map<String, Object>> reviews(@RequestParam(required = false) Long policyId,
                                             @RequestParam(defaultValue = "pending") String status) {
        return reviews.list(policyId, status);
    }

    @PostMapping("/reviews/{id}/resolve")
    public void resolveReview(@PathVariable Long id, @RequestBody Map<String, String> body) {
        reviews.resolve(id, body.get("resolution"));
    }
}
