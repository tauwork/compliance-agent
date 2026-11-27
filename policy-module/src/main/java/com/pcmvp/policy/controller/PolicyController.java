package com.pcmvp.policy.controller;

import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.ingest.PolicyIngestService;
import com.pcmvp.policy.service.PolicyService;
import com.pcmvp.policy.structure.PolicyStructureService;
import com.pcmvp.policy.structure.model.PersistResult;
import com.pcmvp.policy.structure.model.StructuredDocument;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/policies")
public class PolicyController {

    private final PolicyService service;
    private final com.pcmvp.policy.service.PolicyDocService docs;
    private final PolicyStructureService structureService;
    private final PolicyIngestService ingestService;

    public PolicyController(PolicyService service, com.pcmvp.policy.service.PolicyDocService docs,
                            PolicyStructureService structureService, PolicyIngestService ingestService) {
        this.service = service;
        this.docs = docs;
        this.structureService = structureService;
        this.ingestService = ingestService;
    }

    @GetMapping("/tree")
    public List<Map<String, Object>> tree() {
        return service.tree();
    }

    @PostMapping("/categories")
    public com.pcmvp.policy.domain.PolicyCategory createCategory(@RequestBody Map<String, String> body) {
        return service.createCategory(body.get("name"));
    }

    @PostMapping("/libraries")
    public com.pcmvp.policy.domain.PolicyLibrary createLibrary(@RequestBody Map<String, Object> body) {
        Object categoryId = body.get("categoryId");
        Long id = categoryId == null ? null : Long.valueOf(categoryId.toString());
        return service.createLibrary(id, (String) body.get("name"), (String) body.get("description"));
    }

    @GetMapping
    public List<Policy> list(@RequestParam(required = false) Long libraryId,
                             @RequestParam(required = false) String validity) {
        return service.list(libraryId, validity);
    }

    @GetMapping("/{id}")
    public Policy get(@PathVariable Long id) {
        return service.get(id);
    }

    /** 政策详情：政策+条款+义务五级视图（M1简化版，M2补控制点与规则草稿联动） */
    @GetMapping("/{id}/decompose")
    public Map<String, Object> decomposeView(@PathVariable Long id) {
        return service.detail(id);
    }

    @PostMapping
    public Policy create(@RequestBody Policy p) {
        return service.create(p);
    }

    @PutMapping("/{id}")
    public Policy update(@PathVariable Long id, @RequestBody Policy p) {
        return service.update(id, p);
    }

    @GetMapping("/{id}/chunks")
    public List<com.pcmvp.policy.domain.PolicyChunk> chunks(@PathVariable Long id) {
        return docs.chunks(id);
    }

    @PostMapping("/{id}/chunks/rebuild")
    public List<com.pcmvp.policy.domain.PolicyChunk> rebuild(@PathVariable Long id) {
        return docs.rebuild(id);
    }

    @PutMapping("/{id}/chunks/{chunkId}")
    public com.pcmvp.policy.domain.PolicyChunk saveChunk(@PathVariable Long id, @PathVariable Long chunkId,
                                                         @RequestBody com.pcmvp.policy.domain.PolicyChunk in) {
        return docs.saveChunk(id, chunkId, in.getContent(), in.getEnabled());
    }

    @DeleteMapping("/{id}/chunks/{chunkId}")
    public void deleteChunk(@PathVariable Long id, @PathVariable Long chunkId) {
        docs.deleteChunk(id, chunkId);
    }

    @GetMapping("/{id}/qas")
    public List<com.pcmvp.policy.domain.PolicyQa> qas(@PathVariable Long id) {
        return docs.qas(id);
    }

    @PostMapping("/{id}/qas/generate")
    public List<com.pcmvp.policy.domain.PolicyQa> generateQas(@PathVariable Long id,
                                                             @RequestParam(defaultValue = "false") boolean replace) {
        return docs.generateQas(id, replace);
    }

    @PostMapping("/{id}/qas")
    public com.pcmvp.policy.domain.PolicyQa addQa(@PathVariable Long id, @RequestBody com.pcmvp.policy.domain.PolicyQa in) {
        return docs.addQa(id, in.getQuestion(), in.getAnswer());
    }

    @DeleteMapping("/{id}/qas/{qaId}")
    public void deleteQa(@PathVariable Long id, @PathVariable Long qaId) {
        docs.deleteQa(id, qaId);
    }

    @GetMapping("/{id}/rules")
    public List<com.pcmvp.rule.domain.Rule> rules(@PathVariable Long id) {
        return service.rulesOf(id);
    }

    // ---------------- 结构层（B1a）：预览 / 单政策重建 / 全量回填 ----------------

    /**
     * 粘贴全文的结构预览：不落库、不建草稿，用于“先看结构、再确认入库”。
     * <p>字段与文件摄取预览一致，前端复用同一块结构预览表格。
     */
    @PostMapping("/structure/preview")
    public Map<String, Object> structurePreviewText(@RequestBody(required = false) Map<String, String> body) {
        return ingestService.previewText(body == null ? null : body.get("text"));
    }

    /** 纯解析预览，不写库；与正式重建共用 StructureScanner，保证“预览=入库”。 */
    @GetMapping("/{id}/structure/preview")
    public Map<String, Object> structurePreview(@PathVariable Long id) {
        StructuredDocument doc = structureService.build(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", doc.structureMode());
        out.put("clauses", doc.clauses());
        out.put("chunks", doc.chunks());
        out.put("warnings", doc.warnings());
        return out;
    }

    /** 单政策重建：dryRun=true 只解析并返回统计，不落库；dryRun=false 走 upsert + 软失效。 */
    @PostMapping("/{id}/structure/rebuild")
    public PersistResult structureRebuild(@PathVariable Long id,
                                          @RequestParam(defaultValue = "false") boolean dryRun) {
        StructuredDocument doc = structureService.build(id);
        return structureService.persist(id, doc, dryRun);
    }

    /**
     * 全量/指定政策回填。每篇政策单独一个事务（persist 走代理），单篇失败不影响其它政策。
     * <p>仅内网运维使用；当前项目无鉴权，不要暴露到公网。
     */
    @PostMapping("/structure/backfill")
    public List<Map<String, Object>> backfill(@RequestParam(defaultValue = "true") boolean dryRun,
                                              @RequestParam(required = false) List<Long> policyIds) {
        List<Policy> policies = policyIds == null || policyIds.isEmpty()
                ? service.list(null, null)
                : policyIds.stream().map(service::get).toList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Policy p : policies) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("policyId", p.getId());
            row.put("title", p.getTitle());
            row.put("dryRun", dryRun);
            try {
                StructuredDocument doc = structureService.build(p.getId());
                PersistResult r = structureService.persist(p.getId(), doc, dryRun);
                row.put("mode", doc.structureMode());
                row.put("clauses", doc.clauses().size());
                row.put("chunks", doc.chunks().size());
                row.put("result", r);
            } catch (RuntimeException e) {
                row.put("error", e.getMessage());
            }
            out.add(row);
        }
        return out;
    }

    /** 人工修正义务/控制点（AI产出可改，标记revised_by=human） */
    @PutMapping("/obligations/{id}")
    public com.pcmvp.policy.domain.Obligation reviseObligation(
            @PathVariable Long id,
            @RequestBody com.pcmvp.policy.domain.Obligation in) {
        return service.reviseObligation(id, in);
    }
}
