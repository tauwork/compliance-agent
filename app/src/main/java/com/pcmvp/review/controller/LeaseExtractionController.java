package com.pcmvp.review.controller;

import com.pcmvp.review.service.AttachmentExtractionService;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.MaterialChecklistItem;
import com.pcmvp.rule.model.SegmentException;
import com.pcmvp.rule.service.EntryGateService;
import com.pcmvp.rule.service.MaterialChecklistService;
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
 * 租赁申报附件读取：上传合同/批复/备案/权属等附件，返回可预填的表单事实 + 本条线材料/内容核对结果 + 原文依据。
 * <p>只做“预填与核查”，不生成结论；用户确认后仍走 /api/precheck/lease 规则判定。
 * 要核对的材料与内容来自所选条线的材料核对模板，条线必填。
 */
@RestController
public class LeaseExtractionController {

    private static final long MAX_BYTES = 20L * 1024 * 1024;

    private final AttachmentExtractionService extraction;
    private final MaterialChecklistService checklist;
    private final EntryGateService entryGate;

    public LeaseExtractionController(AttachmentExtractionService extraction, MaterialChecklistService checklist,
                                     EntryGateService entryGate) {
        this.extraction = extraction;
        this.checklist = checklist;
        this.entryGate = entryGate;
    }

    @PostMapping("/api/precheck/lease/extract")
    public Map<String, Object> extract(@RequestParam("files") List<MultipartFile> files,
                                       @RequestParam(required = false) String leaseSegment,
                                       @RequestParam(required = false) List<String> slots) {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("请选择要读取的附件");
        }
        LeaseSegment segment = LeaseSegment.parse(leaseSegment);
        if (segment == null) {
            throw SegmentException.required("读取附件前必须先选择业务条线（政府物业 / 集体物业）");
        }
        if (slots != null && !slots.isEmpty() && slots.size() != files.size()) {
            throw new IllegalArgumentException("附件槽位数量与文件数量不一致");
        }
        List<AttachmentExtractionService.Source> sources = new ArrayList<>();
        List<String> recognizedSlots = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            MultipartFile file = files.get(i);
            if (file == null || file.isEmpty()) continue;
            if (file.getSize() > MAX_BYTES) {
                throw new IllegalArgumentException("附件不能超过 20MB：" + file.getOriginalFilename());
            }
            String slot = slots != null && i < slots.size() ? slots.get(i) : null;
            slot = slot == null ? null : slot.trim();
            if (slot != null && slot.isEmpty()) slot = null;
            if (slot != null) {
                if (!entryGate.isKnownSlot("lease", slot)) {
                    throw new IllegalArgumentException("不支持的附件槽位：" + slot);
                }
                if (!recognizedSlots.contains(slot)) recognizedSlots.add(slot);
            }
            try {
                sources.add(new AttachmentExtractionService.Source(file.getOriginalFilename(), file.getBytes(), slot));
            } catch (IOException e) {
                throw new IllegalArgumentException("附件读取失败：" + file.getOriginalFilename());
            }
        }
        List<MaterialChecklistItem> template = checklist.materialChecklist("lease", false, segment.name());
        AttachmentExtractionService.Result result = extraction.extract(sources, template);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("form", AttachmentExtractionService.toFormPatch(result.facts()));
        // 材料名 → FOUND/UNKNOWN；「材料名｜应写明内容」→ FOUND/MISSING/UNKNOWN，供前端预填材料核对行。
        out.put("materials", result.materials());
        out.put("contents", result.contents());
        out.put("evidence", result.evidence());
        out.put("source", result.source());
        out.put("note", result.note());
        // 识别到的槽位清单：前端写入 attachmentSlots，提交预审时回传供入口门禁校验。
        out.put("slots", recognizedSlots);
        // 附件的可读文本：提交预审时原样带回，供内容核查规则阅读文件。
        out.put("documents", result.documents());
        return out;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
    }
}
