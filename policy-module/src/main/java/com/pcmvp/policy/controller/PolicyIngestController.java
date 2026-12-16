package com.pcmvp.policy.controller;

import com.pcmvp.policy.dedup.PolicyDuplicateException;
import com.pcmvp.policy.ingest.IngestDuplicateException;
import com.pcmvp.policy.ingest.PolicyIngestService;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import org.springframework.http.HttpStatus;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 政策多格式摄取入口。与既有的 POST /api/policies（粘贴）并存，互不影响。
 * <p>路径用 fileId 而不是 policyId：摄取阶段还没有政策记录，确认时才创建。
 */
@RestController
@RequestMapping("/api/policies/ingest")
public class PolicyIngestController {

    private final PolicyIngestService service;

    public PolicyIngestController(PolicyIngestService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> ingest(
            @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) Long libraryId,
            @RequestParam(required = false) String title,
            @RequestParam(required = false) String docNo,
            @RequestParam(required = false) String issuer,
            @RequestParam(required = false) String effectDate,
            @RequestParam(required = false) String expireDate) {
        return ResponseEntity.ok(service.ingest(file, libraryId, title, docNo, issuer, effectDate, expireDate));
    }

    @GetMapping("/{fileId}")
    public Map<String, Object> detail(@PathVariable Long fileId) {
        return service.detail(fileId);
    }

    @GetMapping("/pending")
    public List<Map<String, Object>> pending(@RequestParam(required = false) Long libraryId) {
        return service.pending(libraryId);
    }

    @PutMapping("/{fileId}/text")
    public Map<String, Object> saveText(@PathVariable Long fileId, @RequestBody Map<String, Object> body) {
        return service.saveText(fileId, body);
    }

    @PostMapping("/{fileId}/reparse")
    public Map<String, Object> reparse(@PathVariable Long fileId) {
        return service.reparse(fileId);
    }

    /** 手动重试/启动 OCR：用于首次上传时 OCR 未配置、后来才配上的场景 */
    @PostMapping("/{fileId}/ocr")
    public Map<String, Object> startOcr(@PathVariable Long fileId) {
        return service.startOcr(fileId);
    }

    @PostMapping("/{fileId}/confirm")
    public Map<String, Object> confirm(@PathVariable Long fileId,
                                       @RequestBody(required = false) Map<String, String> body) {
        return service.confirm(fileId,
                body == null ? null : body.get("dedupReason"),
                body == null ? null : body.get("segmentOverrideReason"));
    }

    @DeleteMapping("/{fileId}")
    public Map<String, Object> abandon(@PathVariable Long fileId) {
        service.abandon(fileId);
        return Map.of("ok", true);
    }

    /** 原页渲染：对照校对用，没有原图的校对等于闭眼改字 */
    @GetMapping("/{fileId}/page/{pageNo}/image")
    public ResponseEntity<byte[]> pageImage(@PathVariable Long fileId, @PathVariable int pageNo) {
        byte[] png = service.pageImage(fileId, pageNo);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(png);
    }

    @ExceptionHandler(IngestDuplicateException.class)
    public ResponseEntity<Map<String, Object>> onDuplicate(IngestDuplicateException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", "POLICY_FILE_DUPLICATE");
        body.put("message", "该文件已入库");
        body.putAll(service.duplicateInfo(e.policyId(), e.fileId()));
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    /** 正文级去重拦截（跨渠道）：与粘贴入库共用同一套判定。 */
    @ExceptionHandler(PolicyDuplicateException.class)
    public ResponseEntity<Map<String, Object>> onContentDuplicate(PolicyDuplicateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(e.body());
    }

    @ExceptionHandler(DocumentParseException.class)
    public ResponseEntity<Map<String, Object>> onParseFailed(DocumentParseException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("message", e.getMessage() == null ? "解析失败" : e.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> onTooLarge(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("message", "文件超过上传大小上限"));
    }

    /**
     * 业务异常统一带 message 返回。Spring 默认错误页把 reason 藏起来了，
     * 前端只能显示"上传失败"，用户不知道该改格式还是改大小。
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> onBusiness(ResponseStatusException e) {
        String reason = e.getReason() == null ? "请求处理失败" : e.getReason();
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("message", reason));
    }
}
