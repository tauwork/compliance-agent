package com.pcmvp.review.controller;

import com.pcmvp.review.service.AttachmentExtractionService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 租赁申报附件读取：上传合同/批复/备案/权属等附件，返回可预填的表单事实 + 条款/材料清单 + 原文依据。
 * <p>只做“预填与核查”，不生成结论；用户确认后仍走 /api/precheck/lease 规则判定。
 */
@RestController
public class LeaseExtractionController {

    private static final long MAX_BYTES = 20L * 1024 * 1024;

    private final AttachmentExtractionService extraction;

    public LeaseExtractionController(AttachmentExtractionService extraction) {
        this.extraction = extraction;
    }

    @PostMapping("/api/precheck/lease/extract")
    public Map<String, Object> extract(@RequestParam("files") List<MultipartFile> files) {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("请选择要读取的附件");
        }
        List<AttachmentExtractionService.Source> sources = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()) continue;
            if (file.getSize() > MAX_BYTES) {
                throw new IllegalArgumentException("附件不能超过 20MB：" + file.getOriginalFilename());
            }
            try {
                sources.add(new AttachmentExtractionService.Source(file.getOriginalFilename(), file.getBytes()));
            } catch (IOException e) {
                throw new IllegalArgumentException("附件读取失败：" + file.getOriginalFilename());
            }
        }
        AttachmentExtractionService.Result result = extraction.extract(sources);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("form", AttachmentExtractionService.toFormPatch(result.facts()));
        out.put("contractTerms", result.contractTerms());
        out.put("materials", result.materials());
        out.put("planItems", result.planItems());
        // 按材料名/内容名（域级中文名，与材料核对模板逐字同源）索引的三态，供前端 exact-match 预填材料核对行。
        out.put("materialsByName", byDisplayName(result.materials(), AttachmentExtractionService.MATERIALS));
        out.put("planItemsByName", byDisplayName(result.planItems(), AttachmentExtractionService.PLAN_ITEMS));
        out.put("evidence", result.evidence());
        out.put("contractTermsComplete", result.facts().get("contract_terms_complete"));
        out.put("contractTermsMissing", result.facts().getOrDefault("contract_terms_missing", ""));
        out.put("source", result.source());
        out.put("note", result.note());
        // 附件的可读文本：提交预审时原样带回，供内容核查规则阅读文件。
        out.put("documents", result.documents());
        return out;
    }

    private static Map<String, String> byDisplayName(Map<String, String> statuses, Map<String, String> displayNames) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : statuses.entrySet()) {
            String name = displayNames.get(e.getKey());
            if (name != null) out.put(name, e.getValue());
        }
        return out;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
    }
}
