package com.pcmvp.review.controller;

import com.pcmvp.review.domain.BizDocumentFile;
import com.pcmvp.review.service.DocumentReviewService;
import com.pcmvp.review.service.LeaseDocumentService;
import com.pcmvp.review.service.ReviewScenarioService;
import org.springframework.core.io.PathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/review")
public class DocumentReviewController {

    private final DocumentReviewService reviews;
    private final ReviewScenarioService scenarios;
    private final com.pcmvp.review.service.DocumentCatalogService catalog;
    private final com.pcmvp.review.service.DocumentAuditService audits;
    private final LeaseDocumentService leaseForms;
    private final com.pcmvp.review.service.GeneralDocumentService generalForms;

    public DocumentReviewController(DocumentReviewService reviews, ReviewScenarioService scenarios,
                                    com.pcmvp.review.service.DocumentCatalogService catalog,
                                    com.pcmvp.review.service.DocumentAuditService audits,
                                    LeaseDocumentService leaseForms,
                                    com.pcmvp.review.service.GeneralDocumentService generalForms) {
        this.reviews = reviews;
        this.scenarios = scenarios;
        this.catalog = catalog;
        this.audits = audits;
        this.leaseForms = leaseForms;
        this.generalForms = generalForms;
    }

    @GetMapping("/documents/tree")
    public Object documentTree(@RequestParam(required = false) String stage) {
        return catalog.tree(stage);
    }

    @PostMapping("/documents/categories")
    public Object createDocumentCategory(@RequestBody Map<String, String> body) {
        return catalog.createCategory(body.get("name"));
    }

    @PutMapping("/documents/categories/{id}")
    public Object renameDocumentCategory(@PathVariable long id, @RequestBody Map<String, String> body) {
        return catalog.renameCategory(id, body.get("name"));
    }

    @DeleteMapping("/documents/categories/{id}")
    public void deleteDocumentCategory(@PathVariable long id) {
        catalog.deleteCategory(id);
    }

    @PostMapping("/documents/libraries")
    public Object createDocumentLibrary(@RequestBody Map<String, Object> body) {
        Object categoryId = body.get("categoryId");
        Long id = categoryId == null ? null : Long.valueOf(categoryId.toString());
        return catalog.createLibrary(id, text(body, "name"), text(body, "description"),
                text(body, "scenario"), text(body, "leaseSegment"));
    }

    @PutMapping("/documents/libraries/{id}")
    public Object renameDocumentLibrary(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return catalog.renameLibrary(id, text(body, "name"));
    }

    @DeleteMapping("/documents/libraries/{id}")
    public void deleteDocumentLibrary(@PathVariable long id) {
        catalog.deleteLibrary(id);
    }

    @GetMapping("/documents")
    public Object documents(@RequestParam(required = false) String stage) {
        return reviews.listDocuments(stage);
    }

    @PostMapping("/documents")
    public Object create(@RequestBody Map<String, Object> body) {
        Map<String, Object> created = reviews.create(text(body, "name"), text(body, "reviewText"), text(body, "scenario"),
                text(body, "stage"), longOrNull(body.get("libraryId")));
        return generalForms.rewriteIfGeneral(longValue(created.get("id")));
    }

    @PostMapping("/documents/{id}/formal")
    public Object promote(@PathVariable long id) {
        return reviews.promote(id);
    }

    @GetMapping("/scenarios")
    public Object scenarios() {
        return scenarios.overview();
    }

    @PostMapping("/scenarios")
    public Object createScenario(@RequestBody Map<String, Object> body) {
        return scenarios.create(text(body, "name"), text(body, "remark"),
                longs(body.get("documentLibraryIds")), longs(body.get("libraryIds")),
                longs(body.get("ruleSetIds")), longs(body.get("ontologyLibraryIds")),
                text(body, "leaseSegment"));
    }

    @PutMapping("/scenarios/{id}")
    public Object updateScenario(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return scenarios.update(id, text(body, "name"), text(body, "remark"),
                longs(body.get("documentLibraryIds")), longs(body.get("libraryIds")),
                longs(body.get("ruleSetIds")), longs(body.get("ontologyLibraryIds")),
                text(body, "leaseSegment"));
    }

    @DeleteMapping("/scenarios/{id}")
    public void deleteScenario(@PathVariable long id) {
        scenarios.delete(id);
    }

    @GetMapping("/documents/{id}")
    public Object detail(@PathVariable long id) {
        return reviews.detail(id);
    }

    @PutMapping("/documents/{id}")
    public Object update(@PathVariable long id, @RequestBody Map<String, Object> body) {
        if (body != null && body.containsKey("form")) {
            Map<String, Object> saved = reviews.saveForm(id, body.get("form"), body.get("auditContract"), text(body, "note"));
            if ("lease".equals(String.valueOf(saved.get("scenario")))
                    || "process".equals(String.valueOf(saved.get("stage")))) {
                return leaseForms.rewriteContract(id);
            }
            return saved;
        }
        reviews.update(id, text(body, "name"), text(body, "reviewText"));
        return generalForms.rewriteIfGeneral(id);
    }

    @DeleteMapping("/documents/{id}")
    public void deleteDocument(@PathVariable long id) {
        reviews.deleteDocument(id);
    }

    @PostMapping("/documents/{id}/extract")
    public Object extractLease(@PathVariable long id) {
        return leaseForms.extract(id);
    }

    @GetMapping("/documents/{id}/extract/status")
    public Object extractLeaseStatus(@PathVariable long id) {
        return leaseForms.extractionStatus(id);
    }

    @PostMapping("/documents/{id}/contract")
    public Object rewriteContract(@PathVariable long id) {
        return leaseForms.rewriteContract(id);
    }

    @PostMapping("/documents/{id}/files")
    public Object upload(@PathVariable long id, @RequestParam("file") MultipartFile file,
                         @RequestParam(required = false) String slot) {
        Object saved = reviews.addFile(id, file, slot);
        generalForms.rewriteIfGeneral(id);
        return saved;
    }

    @GetMapping("/documents/{id}/files/{fileId}")
    public ResponseEntity<PathResource> download(@PathVariable long id, @PathVariable long fileId) {
        BizDocumentFile row = reviews.fileOf(id, fileId);
        PathResource resource = new PathResource(reviews.filePath(row));
        MediaType type = MediaType.APPLICATION_OCTET_STREAM;
        if (row.getContentType() != null && !row.getContentType().isBlank()) {
            try {
                type = MediaType.parseMediaType(row.getContentType());
            } catch (Exception ignored) {
                type = MediaType.APPLICATION_OCTET_STREAM;
            }
        }
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(row.getFileName(), StandardCharsets.UTF_8)
                        .build()
                        .toString())
                .body(resource);
    }

    @DeleteMapping("/documents/{id}/files/{fileId}")
    public void deleteFile(@PathVariable long id, @PathVariable long fileId) {
        reviews.deleteFile(id, fileId);
        generalForms.rewriteIfGeneral(id);
    }

    @PostMapping("/documents/{id}/audit")
    public Object audit(@PathVariable long id) {
        return audits.audit(id);
    }

    /** 边审核边推送步骤，页面可以在等待时展示当前做到哪一步。 */
    @PostMapping(value = "/documents/{id}/audit/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter auditStream(@PathVariable long id) {
        SseEmitter emitter = new SseEmitter(180_000L);
        Thread.ofVirtual().start(() -> {
            try {
                List<Map<String, Object>> result = audits.audit(id, step -> send(emitter, "step", step));
                send(emitter, "done", result);
                emitter.complete();
            } catch (Exception ex) {
                String message = ex.getMessage() == null || ex.getMessage().isBlank() ? "审核失败" : ex.getMessage();
                try {
                    send(emitter, "error", Map.of("message", message));
                    emitter.complete();
                } catch (Exception ignored) {
                    emitter.completeWithError(ex);
                }
            }
        });
        return emitter;
    }

    private static void send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @PostMapping("/documents/{id}/records")
    public Object record(@PathVariable long id, @RequestBody Map<String, Object> body) {
        return reviews.addManualRecord(id, text(body, "result"), text(body, "summary"));
    }

    @GetMapping("/records")
    public Object records(@RequestParam(required = false) String type) {
        return reviews.listRecords(type);
    }

    /** 审核记录存档的判定视图，点击记录行回看命中全貌；无存档返回 null。 */
    @GetMapping("/records/{recordId}/decision-view")
    public Object recordDecisionView(@PathVariable long recordId) {
        return reviews.decisionViewOf(recordId);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
    }

    private static String text(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static List<Long> longs(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<Long> out = new java.util.ArrayList<>();
        for (Object value : list) {
            if (value == null || String.valueOf(value).isBlank()) continue;
            out.add(Long.valueOf(String.valueOf(value)));
        }
        return out;
    }

    private static long longValue(Object value) {
        if (value instanceof Number number) return number.longValue();
        return Long.parseLong(String.valueOf(value));
    }

    private static Long longOrNull(Object value) {
        if (value == null || String.valueOf(value).isBlank()) return null;
        return Long.valueOf(String.valueOf(value));
    }
}
