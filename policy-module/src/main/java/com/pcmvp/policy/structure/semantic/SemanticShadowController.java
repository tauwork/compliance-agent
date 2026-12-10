package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.structure.semantic.persist.SemanticPersistService;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Phase 2 语义 shadow。
 *
 * <p>GET  /api/policies/{id}/structure/semantic
 * <p>POST /api/policies/{id}/structure/semantic/persist
 *
 * <p>语义查询不替代已发布规则。POST /structure/cut 才写 chunk 和条款项。
 */
@RestController
@RequestMapping("/api/policies")
public class SemanticShadowController {

    private final SemanticPersistService service;
    private final LeaseDocumentCutter cutter;
    private final LeaseRuleRelease release;

    @Value("${app.structure.semantic.enabled:true}")
    private boolean enabled;

    public SemanticShadowController(SemanticPersistService service, LeaseDocumentCutter cutter,
                                   LeaseRuleRelease release) {
        this.service = service;
        this.cutter = cutter;
        this.release = release;
    }

    @GetMapping("/{id}/structure/semantic")
    public SemanticResult semantic(@PathVariable Long id,
                                   @RequestParam(required = false) String profile) {
        requireEnabled();
        try {
            return service.analyze(id, profile);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @PostMapping("/{id}/structure/semantic/persist")
    public SemanticPersistService.Summary persist(@PathVariable Long id,
                                                  @RequestParam(required = false) String profile) {
        requireEnabled();
        try {
            return service.persist(id, profile);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    /** 按 document-cut.yml 重切租赁政策的 chunk 和条款项。规则只由拆解管线生成。 */
    @PostMapping("/structure/cut")
    public List<LeaseDocumentCutter.CutSummary> cutAll() {
        requireEnabled();
        return cutter.cutConfigured();
    }

    /**
     * 已发布规则改挂到当前条款项，并补 rule_version。不启用草稿，不改 DSL。
     * 会写库，验收当前数据时不要调用。
     */
    @PostMapping("/structure/rules/release")
    public LeaseRuleRelease.ReleaseSummary releasePublished(@RequestParam(required = false) String scenario) {
        requireEnabled();
        return release.releasePublished(scenario);
    }

    @PostMapping("/{id}/structure/cut")
    public LeaseDocumentCutter.CutSummary cutOne(@PathVariable Long id) {
        requireEnabled();
        try {
            return cutter.cut(id);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "semantic shadow disabled");
        }
    }
}
