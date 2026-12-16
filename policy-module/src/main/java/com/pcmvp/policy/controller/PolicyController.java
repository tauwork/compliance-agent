package com.pcmvp.policy.controller;

import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicySourceFile;
import com.pcmvp.policy.dedup.PolicyDedupService;
import com.pcmvp.policy.dedup.PolicyDuplicateException;
import com.pcmvp.policy.ingest.PolicyIngestService;
import com.pcmvp.policy.security.PolicyAdminGuard;
import com.pcmvp.policy.service.ClauseItemService;
import com.pcmvp.policy.service.LegalReferenceService;
import com.pcmvp.policy.service.PolicyDeletionService;
import com.pcmvp.policy.service.PolicyService;
import com.pcmvp.policy.service.RuleCoverageService;
import com.pcmvp.policy.structure.PolicyStructureService;
import com.pcmvp.policy.structure.model.PersistResult;
import com.pcmvp.policy.structure.model.StructuredDocument;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.PathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
    private final PolicyDedupService dedupService;
    private final PolicyDeletionService deletionService;
    private final RuleCoverageService coverage;
    private final ClauseItemService clauseItems;
    private final LegalReferenceService legalRefs;
    private final ObjectProvider<PolicyAdminGuard> adminGuard;

    public PolicyController(PolicyService service, com.pcmvp.policy.service.PolicyDocService docs,
                            PolicyStructureService structureService, PolicyIngestService ingestService,
                            PolicyDedupService dedupService, PolicyDeletionService deletionService,
                            RuleCoverageService coverage, ClauseItemService clauseItems,
                            LegalReferenceService legalRefs, ObjectProvider<PolicyAdminGuard> adminGuard) {
        this.service = service;
        this.docs = docs;
        this.structureService = structureService;
        this.ingestService = ingestService;
        this.dedupService = dedupService;
        this.deletionService = deletionService;
        this.coverage = coverage;
        this.clauseItems = clauseItems;
        this.legalRefs = legalRefs;
        this.adminGuard = adminGuard;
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
        return service.createLibrary(id, stringValue(body.get("name")), stringValue(body.get("description")),
                stringValue(body.get("groupCode")), stringValue(body.get("leaseSegment")));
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

    /** 原文件摘要：是否有落盘文件、文件名与类型。正文仍走政策本身的 sourceText。 */
    @GetMapping("/{id}/source")
    public Map<String, Object> source(@PathVariable Long id) {
        return ingestService.sourceMeta(id);
    }

    @GetMapping("/{id}/source/file")
    public ResponseEntity<PathResource> sourceFile(@PathVariable Long id) {
        PolicySourceFile row = ingestService.storedFile(id);
        var path = ingestService.sourcePath(row);
        if (!Files.exists(path)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "原文件已不在磁盘上");
        }
        MediaType type = MediaType.APPLICATION_OCTET_STREAM;
        if (row.getMimeType() != null && !row.getMimeType().isBlank()) {
            try {
                type = MediaType.parseMediaType(row.getMimeType());
            } catch (Exception ignored) {
                type = MediaType.APPLICATION_OCTET_STREAM;
            }
        }
        String name = row.getOriginalName() == null || row.getOriginalName().isBlank()
                ? "source" : row.getOriginalName();
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(name, StandardCharsets.UTF_8)
                        .build()
                        .toString())
                .body(new PathResource(path));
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

    /** 切换政策类别：同步迁移该政策拆解出的规则到目标类别的规则集。 */
    @PutMapping("/{id}/library")
    public Map<String, Object> changeLibrary(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return service.changeLibrary(id, longValue(body.get("libraryId")));
    }

    /** 物理删除政策及其派生数据。破坏性操作，只允许管理员。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id,
                                       @RequestHeader(value = "X-User-Id", required = false) Long userId) {
        PolicyAdminGuard guard = adminGuard.getIfAvailable();
        if (guard == null || userId == null || !guard.isAdmin(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅管理员可以删除知识库文档");
        }
        deletionService.delete(id, userId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/chunks")
    public List<com.pcmvp.policy.domain.PolicyChunk> chunks(@PathVariable Long id) {
        return docs.visibleChunks(id);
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

    /** 条款级规则生成台账：已生成规则 + 未生成原因/缺失字段，服务政策详情页的"未生成条款"视图。 */
    @GetMapping("/{id}/rule-coverage")
    public Map<String, Object> ruleCoverage(@PathVariable Long id) {
        return coverage.coverage(id);
    }

    /** 条内分项：款/项/句 + 语义角色。 */
    @GetMapping("/{id}/clause-items")
    public List<com.pcmvp.policy.domain.ClauseItem> clauseItemList(@PathVariable Long id) {
        return clauseItems.list(id);
    }

    /** 重新分项（会级联清空该项级台账，需随后重新拆解）。 */
    @PostMapping("/{id}/clause-items/rebuild")
    public List<com.pcmvp.policy.domain.ClauseItem> rebuildClauseItems(@PathVariable Long id) {
        return clauseItems.rebuild(id);
    }

    /** 条款中引用的外部法律/法规，默认只展示，不生成规则。 */
    @GetMapping("/{id}/legal-references")
    public List<Map<String, Object>> legalReferences(@PathVariable Long id) {
        return legalRefs.list(id);
    }

    /** 预填标注表：条款项 + 建议处置 + 缺失字段，供人工标注/导出。 */
    @GetMapping("/{id}/lease-annotation")
    public List<Map<String, Object>> leaseAnnotation(@PathVariable Long id) {
        return coverage.annotationRows(id);
    }

    @GetMapping("/{id}/lease-annotation.csv")
    public ResponseEntity<byte[]> leaseAnnotationCsv(@PathVariable Long id) {
        byte[] bom = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] body = coverage.annotationCsv(id).getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, out, 0, bom.length);
        System.arraycopy(body, 0, out, bom.length, body.length);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("lease-annotation-" + id + ".csv").build().toString())
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(out);
    }

    // ---------------- 结构层（B1a）：预览 / 单政策重建 / 全量回填 ----------------

    /**
     * 粘贴全文的结构预览：不落库、不建草稿，用于“先看结构、再确认入库”。
     * <p>同时返回 L1/L2/L3 去重结果，字段与文件摄取预览一致，前端复用同一块结构预览表格。
     */
    @PostMapping("/structure/preview")
    public Map<String, Object> structurePreviewText(@RequestBody(required = false) Map<String, Object> body) {
        String text = body == null ? null : stringValue(body.get("text"));
        String docNo = body == null ? null : stringValue(body.get("docNo"));
        String title = body == null ? null : stringValue(body.get("title"));
        Long libraryId = body == null ? null : longValue(body.get("libraryId"));
        return ingestService.previewText(text, docNo, libraryId, title);
    }

    /**
     * 手动回填存量政策的正文指纹；dryRun=true 只统计不写库。
     * <p>启动时会自动回填一次，这个接口用于运维复核或修复历史数据；仅内网使用。
     */
    @PostMapping("/dedup/backfill")
    public Map<String, Object> dedupBackfill(@RequestParam(defaultValue = "true") boolean dryRun) {
        return dedupService.backfill(dryRun);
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

    /** 入库去重拦截：统一 409，响应体带 dedup 明细供前端展示候选政策。 */
    @ExceptionHandler(PolicyDuplicateException.class)
    public ResponseEntity<Map<String, Object>> onDuplicate(PolicyDuplicateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(e.body());
    }

    private static String stringValue(Object v) {
        return v == null ? null : v.toString();
    }

    private static Long longValue(Object v) {
        if (v == null || v.toString().isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(v.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
