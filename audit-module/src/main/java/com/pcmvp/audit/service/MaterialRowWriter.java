package com.pcmvp.audit.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.domain.DeclarationMaterial;
import com.pcmvp.audit.domain.MaterialCheckRow;
import com.pcmvp.audit.mapper.DeclarationMaterialMapper;
import com.pcmvp.rule.model.MaterialChecklistItem;
import com.pcmvp.rule.service.MaterialChecklistService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 「材料核对」行落库 + fact 派生（阶段 2 事实承载 / 阶段 3 解释器消费的桥）：
 * 1. save：把提交人勾选写入 declaration_material，材料名逐字命中 published 模板（护栏，防前端编造）；
 * 2. materialFacts：行数据展开为解释器 fact 键 material:<材料名> / material_content:<材料名>:<内容>，
 *    另派生 material_missing_count / material_content_missing_count 供意见书汇总。
 */
@Service
public class MaterialRowWriter {

    private static final Logger log = LoggerFactory.getLogger(MaterialRowWriter.class);
    private static final ObjectMapper OM = new ObjectMapper();

    private final DeclarationMaterialMapper mapper;
    private final MaterialChecklistService checklist;

    public MaterialRowWriter(DeclarationMaterialMapper mapper, MaterialChecklistService checklist) {
        this.mapper = mapper;
        this.checklist = checklist;
    }

    /**
     * 校验并保存一单的材料核对行。返回写入行数。
     * 护栏：材料名必须逐字出现在该场景 published 模板中，否则整单 400（fail-closed）。
     * <p>租赁场景按条线取模板：另一条线的材料名一律不认。
     */
    public int save(Long declarationId, String declKind, List<MaterialCheckRow> rows, String scenario,
                    String leaseSegment) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        Map<String, MaterialChecklistItem> template = new HashMap<>();
        for (MaterialChecklistItem item : checklist.materialChecklist(scenario, false, leaseSegment)) {
            template.put(item.materialName(), item);
        }
        Set<String> invalid = new HashSet<>();
        for (MaterialCheckRow row : rows) {
            String name = row.getMaterialName() == null ? "" : row.getMaterialName().trim();
            if (!template.containsKey(name)) {
                invalid.add(name);
            }
        }
        if (!invalid.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "材料核对行与申报材料模板不符：" + String.join("、", invalid));
        }
        Set<String> seen = new HashSet<>();
        int saved = 0;
        for (MaterialCheckRow row : rows) {
            String name = row.getMaterialName().trim();
            if (!seen.add(name)) {
                continue;
            }
            DeclarationMaterial m = new DeclarationMaterial();
            m.setDeclarationId(declarationId);
            m.setDeclKind(declKind);
            m.setMaterialName(name);
            MaterialChecklistItem item = template.get(name);
            m.setRequired(item != null && item.required());
            m.setSubmitted(row.getSubmitted());
            m.setContentsJson(toContentsJson(row.getContents()));
            m.setNote(row.getNote());
            m.setCreatedAt(LocalDateTime.now());
            mapper.insert(m);
            saved++;
        }
        log.info("material rows saved declKind={} declarationId={} rows={} templateSize={}",
                declKind, declarationId, saved, template.size());
        return saved;
    }

    /** 行数据 → 解释器 fact 键。未确认为 true 一律 false（fail-closed，命中语义见 DroolsEvalService）。 */
    public static Map<String, Object> materialFacts(List<MaterialCheckRow> rows) {
        Map<String, Object> f = new HashMap<>();
        if (rows == null || rows.isEmpty()) {
            return f;
        }
        int missingMaterial = 0;
        int missingContent = 0;
        for (MaterialCheckRow row : rows) {
            String name = row.getMaterialName() == null ? "" : row.getMaterialName().trim();
            if (name.isBlank()) {
                continue;
            }
            boolean submitted = Boolean.TRUE.equals(row.getSubmitted());
            f.put("material:" + name, submitted);
            if (!submitted) {
                missingMaterial++;
            }
            if (row.getContents() != null) {
                for (MaterialCheckRow.ContentCheck c : row.getContents()) {
                    String content = c.getContent() == null ? "" : c.getContent().trim();
                    if (content.isBlank()) {
                        continue;
                    }
                    boolean present = Boolean.TRUE.equals(c.getPresent());
                    f.put("material_content:" + name + ":" + content, present);
                    if (!present) {
                        missingContent++;
                    }
                }
            }
        }
        f.put("material_missing_count", (double) missingMaterial);
        f.put("material_content_missing_count", (double) missingContent);
        return f;
    }

    /**
     * 已落库的 declaration_material 行 → 解释器 fact 键（全量巡检回放用）。
     * 行缺失的申报单不产生任何 material fact——与提交时未勾选同等对待（fail-closed）。
     */
    public static Map<String, Object> factsOfRows(List<DeclarationMaterial> rows) {
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        List<MaterialCheckRow> converted = new ArrayList<>();
        for (DeclarationMaterial m : rows) {
            MaterialCheckRow r = new MaterialCheckRow();
            r.setMaterialName(m.getMaterialName());
            r.setSubmitted(m.getSubmitted());
            r.setNote(m.getNote());
            if (m.getContentsJson() != null && !m.getContentsJson().isBlank()) {
                try {
                    List<Map<String, Object>> items = OM.readValue(m.getContentsJson(),
                            new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {});
                    List<MaterialCheckRow.ContentCheck> contents = new ArrayList<>();
                    for (Map<String, Object> item : items) {
                        MaterialCheckRow.ContentCheck c = new MaterialCheckRow.ContentCheck();
                        c.setContent(item.get("content") == null ? null : String.valueOf(item.get("content")));
                        c.setPresent(item.get("present") instanceof Boolean b ? b : null);
                        contents.add(c);
                    }
                    r.setContents(contents);
                } catch (Exception ex) {
                    log.warn("contents json unparsable declarationId={} material={}",
                            m.getDeclarationId(), m.getMaterialName());
                }
            }
            converted.add(r);
        }
        return materialFacts(converted);
    }

    private static String toContentsJson(List<MaterialCheckRow.ContentCheck> contents) {
        if (contents == null || contents.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (MaterialCheckRow.ContentCheck c : contents) {
            Map<String, Object> e = new HashMap<>();
            e.put("content", c.getContent());
            e.put("present", c.getPresent());
            e.put("note", "");
            out.add(e);
        }
        try {
            return OM.writeValueAsString(out);
        } catch (Exception ex) {
            log.warn("contents json serialize failed, store as null");
            return null;
        }
    }
}
