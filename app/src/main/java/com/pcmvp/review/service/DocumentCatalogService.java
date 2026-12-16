package com.pcmvp.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.DocumentCategory;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.mapper.BizDocumentMapper;
import com.pcmvp.review.mapper.DocumentCategoryMapper;
import com.pcmvp.review.mapper.DocumentLibraryMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.SegmentException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class DocumentCatalogService {

    private final DocumentCategoryMapper categories;
    private final DocumentLibraryMapper libraries;
    private final BizDocumentMapper documents;
    private final JdbcTemplate jdbc;

    public DocumentCatalogService(DocumentCategoryMapper categories, DocumentLibraryMapper libraries,
                                  BizDocumentMapper documents, JdbcTemplate jdbc) {
        this.categories = categories;
        this.libraries = libraries;
        this.documents = documents;
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> tree(String stage) {
        ensureDefaults();
        boolean formal = "formal".equals(stage);
        String wanted = formal ? "formal" : "process";
        List<BizDocument> docs = documents.selectList(null);
        List<Map<String, Object>> out = new ArrayList<>();
        for (DocumentCategory category : categories.selectList(
                new LambdaQueryWrapper<DocumentCategory>().orderByAsc(DocumentCategory::getId))) {
            List<Map<String, Object>> libs = new ArrayList<>();
            for (DocumentLibrary lib : libraries.selectList(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getCategoryId, category.getId())
                    .orderByAsc(DocumentLibrary::getId))) {
                String libStage = lib.getStage() == null || lib.getStage().isBlank() ? "process" : lib.getStage();
                if (!wanted.equals(libStage)) {
                    continue;
                }
                if (formal && !"lease".equals(lib.getTypeCode())) {
                    continue;
                }
                long count = docs.stream()
                        .filter(doc -> wanted.equals(doc.getStage()) && lib.getId().equals(doc.getLibraryId()))
                        .count();
                boolean hasDocuments = docs.stream().anyMatch(doc -> lib.getId().equals(doc.getLibraryId()));
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", lib.getId());
                row.put("name", lib.getName());
                row.put("description", lib.getDescription());
                row.put("scenario", lib.getScenario());
                row.put("leaseSegment", lib.getLeaseSegment());
                row.put("typeCode", lib.getTypeCode());
                row.put("predefined", Boolean.TRUE.equals(lib.getPredefined()));
                row.put("documentCount", count);
                row.put("hasDocuments", hasDocuments);
                libs.add(row);
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", category.getId());
            node.put("name", category.getName());
            node.put("builtin", "未分类".equals(category.getName()));
            node.put("libraries", libs);
            out.add(node);
        }
        return out;
    }

    public Map<Long, String> names() {
        Map<Long, String> out = new LinkedHashMap<>();
        for (DocumentLibrary lib : libraries.selectList(null)) {
            out.put(lib.getId(), lib.getName());
        }
        return out;
    }

    public DocumentLibrary requireLibrary(Long id) {
        DocumentLibrary lib = id == null ? null : libraries.selectById(id);
        if (lib == null) {
            throw new IllegalArgumentException("单据库不存在");
        }
        return lib;
    }

    /** 预审新建的是临时单据，只归入临时单据库。对不上就放进未归集。 */
    public Long place(String scenario) {
        DocumentLibrary lib = null;
        if (scenario != null && !scenario.isBlank()) {
            lib = libraries.selectOne(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getStage, "process")
                    .eq(DocumentLibrary::getScenario, scenario)
                    .orderByAsc(DocumentLibrary::getId)
                    .last("LIMIT 1"));
        }
        if (lib == null) {
            lib = libraries.selectOne(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getStage, "process")
                    .eq(DocumentLibrary::getTypeCode, "unclassified")
                    .orderByAsc(DocumentLibrary::getId)
                    .last("LIMIT 1"));
        }
        if (lib == null) {
            lib = libraries.selectOne(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getStage, "process")
                    .eq(DocumentLibrary::getName, "未归集")
                    .orderByAsc(DocumentLibrary::getId)
                    .last("LIMIT 1"));
        }
        return lib == null ? null : lib.getId();
    }

    @Transactional
    public DocumentCategory createCategory(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("分类名称必填");
        }
        if ("未分类".equals(name.trim())) {
            throw new IllegalArgumentException("未分类已存在");
        }
        DocumentCategory category = new DocumentCategory();
        category.setName(name.trim());
        category.setCreatedAt(LocalDateTime.now());
        categories.insert(category);
        return category;
    }

    @Transactional
    public DocumentCategory renameCategory(Long id, String name) {
        DocumentCategory category = categories.selectById(id);
        if (category == null) {
            throw new IllegalArgumentException("分类不存在");
        }
        if ("未分类".equals(category.getName())) {
            throw new IllegalArgumentException("未分类不能修改");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("分类名称必填");
        }
        if ("未分类".equals(name.trim())) {
            throw new IllegalArgumentException("不能改成未分类");
        }
        category.setName(name.trim());
        categories.updateById(category);
        return category;
    }

    @Transactional
    public void deleteCategory(Long id) {
        DocumentCategory category = categories.selectById(id);
        if (category == null) {
            throw new IllegalArgumentException("分类不存在");
        }
        if ("未分类".equals(category.getName())) {
            throw new IllegalArgumentException("未分类不能删除");
        }
        DocumentCategory fallback = unclassifiedCategory();
        libraries.update(null, new LambdaUpdateWrapper<DocumentLibrary>()
                .eq(DocumentLibrary::getCategoryId, id)
                .set(DocumentLibrary::getCategoryId, fallback.getId()));
        categories.deleteById(id);
    }

    @Transactional
    public DocumentLibrary renameLibrary(Long id, String name) {
        DocumentLibrary lib = requireLibrary(id);
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("单据库名称必填");
        }
        lib.setName(name.trim());
        libraries.updateById(lib);
        return lib;
    }

    @Transactional
    public void deleteLibrary(Long id) {
        requireLibrary(id);
        Long count = documents.selectCount(new LambdaQueryWrapper<BizDocument>()
                .eq(BizDocument::getLibraryId, id));
        if (count != null && count > 0) {
            throw new IllegalArgumentException("单据库里还有单据，不能删除");
        }
        jdbc.update("DELETE FROM review_scenario_document_library WHERE library_id = ?", id);
        libraries.deleteById(id);
    }

    @Transactional
    public DocumentLibrary createLibrary(Long categoryId, String name, String description,
                                         String scenario, String leaseSegment) {
        if (categoryId == null || categories.selectById(categoryId) == null) {
            throw new IllegalArgumentException("分类不存在");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("单据库名称必填");
        }
        String business = scenario == null || scenario.isBlank() ? null : scenario.trim();
        LeaseSegment segment = LeaseSegment.parse(leaseSegment);
        if ("lease".equals(business) && segment == null) {
            throw SegmentException.required("租赁单据库必须选择租赁条线（政府物业 / 集体物业）");
        }
        if (!"lease".equals(business) && segment != null) {
            throw new IllegalArgumentException("非租赁单据库不能设置租赁条线");
        }
        DocumentLibrary lib = new DocumentLibrary();
        lib.setCategoryId(categoryId);
        lib.setName(name.trim());
        lib.setDescription(description);
        lib.setScenario(business);
        lib.setLeaseSegment(segment == null ? null : segment.name());
        lib.setStage("process");
        lib.setCreatedAt(LocalDateTime.now());
        libraries.insert(lib);
        return lib;
    }

    /** 目录里始终保留「未分类」。没有任何单据库时补一个未归集，删掉之后不再自动建回来。 */
    private void ensureDefaults() {
        DocumentCategory category = unclassifiedCategory();
        Long count = libraries.selectCount(null);
        if (count != null && count > 0) return;
        DocumentLibrary lib = new DocumentLibrary();
        lib.setCategoryId(category.getId());
        lib.setName("未归集");
        lib.setDescription("尚未指定单据库的单据");
        lib.setTypeCode("unclassified");
        lib.setStage("process");
        lib.setPredefined(true);
        lib.setCreatedAt(LocalDateTime.now());
        libraries.insert(lib);
    }

    private DocumentCategory unclassifiedCategory() {
        DocumentCategory category = categories.selectOne(new LambdaQueryWrapper<DocumentCategory>()
                .eq(DocumentCategory::getName, "未分类")
                .orderByAsc(DocumentCategory::getId)
                .last("LIMIT 1"));
        if (category != null) return category;
        category = new DocumentCategory();
        category.setName("未分类");
        category.setCreatedAt(LocalDateTime.now());
        categories.insert(category);
        return category;
    }
}
