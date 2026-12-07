package com.pcmvp.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.DocumentCategory;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.mapper.BizDocumentMapper;
import com.pcmvp.review.mapper.DocumentCategoryMapper;
import com.pcmvp.review.mapper.DocumentLibraryMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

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

    public DocumentCatalogService(DocumentCategoryMapper categories, DocumentLibraryMapper libraries,
                                  BizDocumentMapper documents) {
        this.categories = categories;
        this.libraries = libraries;
        this.documents = documents;
    }

    public List<Map<String, Object>> tree(String stage) {
        List<BizDocument> docs = documents.selectList(new LambdaQueryWrapper<BizDocument>()
                .eq(BizDocument::getStage, "formal".equals(stage) ? "formal" : "process"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (DocumentCategory category : categories.selectList(
                new LambdaQueryWrapper<DocumentCategory>().orderByAsc(DocumentCategory::getId))) {
            List<Map<String, Object>> libs = new ArrayList<>();
            for (DocumentLibrary lib : libraries.selectList(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getCategoryId, category.getId())
                    .orderByAsc(DocumentLibrary::getId))) {
                long count = docs.stream().filter(doc -> lib.getId().equals(doc.getLibraryId())).count();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", lib.getId());
                row.put("name", lib.getName());
                row.put("description", lib.getDescription());
                row.put("scenario", lib.getScenario());
                row.put("documentCount", count);
                libs.add(row);
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", category.getId());
            node.put("name", category.getName());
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

    /** 预审新建单据时按场景归入内置库，对不上就放进未归集。 */
    public Long place(String scenario) {
        DocumentLibrary lib = null;
        if (scenario != null && !scenario.isBlank()) {
            lib = libraries.selectOne(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getScenario, scenario)
                    .orderByAsc(DocumentLibrary::getId)
                    .last("LIMIT 1"));
        }
        if (lib == null) {
            lib = libraries.selectOne(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getName, "未归集")
                    .orderByAsc(DocumentLibrary::getId)
                    .last("LIMIT 1"));
        }
        return lib == null ? null : lib.getId();
    }

    @Transactional
    public DocumentCategory createCategory(String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类名称必填");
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
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分类不存在");
        }
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类名称必填");
        }
        category.setName(name.trim());
        categories.updateById(category);
        return category;
    }

    @Transactional
    public void deleteCategory(Long id) {
        if (categories.selectById(id) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分类不存在");
        }
        List<Long> libraryIds = libraries.selectList(new LambdaQueryWrapper<DocumentLibrary>()
                        .eq(DocumentLibrary::getCategoryId, id))
                .stream().map(DocumentLibrary::getId).toList();
        if (!libraryIds.isEmpty()) {
            DocumentLibrary fallback = libraries.selectOne(new LambdaQueryWrapper<DocumentLibrary>()
                    .eq(DocumentLibrary::getName, "未归集")
                    .notIn(DocumentLibrary::getId, libraryIds)
                    .orderByAsc(DocumentLibrary::getId)
                    .last("LIMIT 1"));
            documents.update(null, new LambdaUpdateWrapper<BizDocument>()
                    .in(BizDocument::getLibraryId, libraryIds)
                    .set(BizDocument::getLibraryId, fallback == null ? null : fallback.getId()));
            libraries.delete(new LambdaQueryWrapper<DocumentLibrary>().eq(DocumentLibrary::getCategoryId, id));
        }
        categories.deleteById(id);
    }

    @Transactional
    public DocumentLibrary createLibrary(Long categoryId, String name, String description) {
        if (categoryId == null || categories.selectById(categoryId) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类不存在");
        }
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单据库名称必填");
        }
        DocumentLibrary lib = new DocumentLibrary();
        lib.setCategoryId(categoryId);
        lib.setName(name.trim());
        lib.setDescription(description);
        lib.setCreatedAt(LocalDateTime.now());
        libraries.insert(lib);
        return lib;
    }
}
