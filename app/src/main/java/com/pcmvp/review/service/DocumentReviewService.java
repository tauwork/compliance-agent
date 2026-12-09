package com.pcmvp.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.audit.review.DocumentReviewSink;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.BizDocumentFile;
import com.pcmvp.review.domain.ReviewRecord;
import com.pcmvp.review.mapper.BizDocumentFileMapper;
import com.pcmvp.review.mapper.BizDocumentMapper;
import com.pcmvp.review.mapper.ReviewRecordMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DocumentReviewService implements DocumentReviewSink {

    private static final long MAX_BYTES = 20L * 1024 * 1024;

    private final BizDocumentMapper documents;
    private final BizDocumentFileMapper files;
    private final ReviewRecordMapper records;
    private final ReviewScenarioService scenarios;
    private final DocumentCatalogService catalog;
    private final Path root;

    public DocumentReviewService(BizDocumentMapper documents, BizDocumentFileMapper files,
                                 ReviewRecordMapper records, ReviewScenarioService scenarios,
                                 DocumentCatalogService catalog) {
        this.documents = documents;
        this.files = files;
        this.records = records;
        this.scenarios = scenarios;
        this.catalog = catalog;
        this.root = Paths.get("review-files").toAbsolutePath().normalize();
    }

    public List<Map<String, Object>> listDocuments(String stage) {
        LambdaQueryWrapper<BizDocument> query = new LambdaQueryWrapper<BizDocument>()
                .orderByDesc(BizDocument::getId);
        if ("formal".equals(stage) || "process".equals(stage)) {
            query.eq(BizDocument::getStage, stage);
        }
        Map<Long, String> names = catalog.names();
        return documents.selectList(query).stream().map(doc -> brief(doc, names)).toList();
    }

    public Map<String, Object> detail(long id) {
        BizDocument doc = require(id);
        Map<String, Object> view = brief(doc, catalog.names());
        view.put("reviewText", doc.getReviewText());
        view.put("files", fileViews(id));
        view.put("records", recordViews(records.selectList(new LambdaQueryWrapper<ReviewRecord>()
                .eq(ReviewRecord::getDocumentId, id)
                .orderByDesc(ReviewRecord::getId))));
        view.put("scenarios", scenarios.matching(doc.getLibraryId()));
        return view;
    }

    @Transactional
    public Map<String, Object> create(String name, String reviewText, String scenario, String stage, Long libraryId) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("请填写单据名称");
        }
        BizDocument doc = new BizDocument();
        doc.setExternalNo("DOC-" + System.currentTimeMillis());
        doc.setName(trimmed);
        doc.setReviewText(blankToNull(reviewText));
        doc.setOrigin("manual");
        doc.setStage("formal".equals(stage) ? "formal" : "process");
        doc.setCreatedAt(LocalDateTime.now());
        if (libraryId != null) {
            com.pcmvp.review.domain.DocumentLibrary lib = catalog.requireLibrary(libraryId);
            doc.setLibraryId(lib.getId());
            doc.setScenario(lib.getScenario() != null ? lib.getScenario() : blankToNull(scenario));
        } else {
            doc.setScenario(blankToNull(scenario));
            doc.setLibraryId(catalog.place(doc.getScenario()));
        }
        documents.insert(doc);
        return detail(doc.getId());
    }

    @Transactional
    public Map<String, Object> update(long id, String name, String reviewText) {
        BizDocument doc = require(id);
        if (name != null && !name.isBlank()) {
            doc.setName(name.trim());
        }
        doc.setReviewText(blankToNull(reviewText));
        documents.updateById(doc);
        return detail(id);
    }

    @Transactional
    public Map<String, Object> promote(long id) {
        BizDocument doc = require(id);
        doc.setStage("formal");
        documents.updateById(doc);
        return detail(id);
    }

    @Transactional
    public Map<String, Object> addFile(long id, MultipartFile upload) {
        require(id);
        if (upload == null || upload.isEmpty()) {
            throw new IllegalArgumentException("请选择审核文件");
        }
        if (upload.getSize() > MAX_BYTES) {
            throw new IllegalArgumentException("审核文件不能超过 20MB");
        }
        String original = upload.getOriginalFilename() == null ? "附件" : Path.of(upload.getOriginalFilename()).getFileName().toString();
        if (original.isBlank() || ".".equals(original) || "..".equals(original)) {
            original = "附件";
        }
        String stored = UUID.randomUUID().toString().replace("-", "") + extension(original);
        Path dir = root.resolve(String.valueOf(id)).normalize();
        Path target = dir.resolve(stored).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalStateException("非法存储路径");
        }
        try {
            Files.createDirectories(dir);
            upload.transferTo(target);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        BizDocumentFile row = new BizDocumentFile();
        row.setDocumentId(id);
        row.setFileName(original);
        row.setContentType(upload.getContentType());
        row.setStoragePath(id + "/" + stored);
        row.setSizeBytes(upload.getSize());
        row.setCreatedAt(LocalDateTime.now());
        files.insert(row);
        return fileView(row);
    }

    public List<BizDocumentFile> filesOf(long documentId) {
        return files.selectList(new LambdaQueryWrapper<BizDocumentFile>()
                .eq(BizDocumentFile::getDocumentId, documentId)
                .orderByDesc(BizDocumentFile::getId));
    }

    /** 读取已存附件原始字节，供附件抽取使用。 */
    public byte[] bytesOf(BizDocumentFile row) {
        if (row == null) return null;
        Path path = root.resolve(row.getStoragePath()).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            return null;
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            return null;
        }
    }

    public BizDocumentFile fileOf(long documentId, long fileId) {
        BizDocumentFile row = files.selectById(fileId);
        if (row == null || !row.getDocumentId().equals(documentId)) {
            throw new IllegalArgumentException("文件不存在");
        }
        return row;
    }

    public Path filePath(BizDocumentFile row) {
        Path path = root.resolve(row.getStoragePath()).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException("文件不存在");
        }
        return path;
    }

    @Transactional
    public void deleteFile(long documentId, long fileId) {
        BizDocumentFile row = fileOf(documentId, fileId);
        Path path = root.resolve(row.getStoragePath()).normalize();
        files.deleteById(fileId);
        if (path.startsWith(root)) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // 记录已删，磁盘文件留着不影响列表
            }
        }
    }

    public List<Map<String, Object>> listRecords(String reviewType) {
        LambdaQueryWrapper<ReviewRecord> q = new LambdaQueryWrapper<ReviewRecord>()
                .orderByDesc(ReviewRecord::getId);
        if (reviewType != null && !reviewType.isBlank() && !"all".equals(reviewType)) {
            q.eq(ReviewRecord::getReviewType, reviewType);
        }
        List<ReviewRecord> rows = records.selectList(q);
        for (ReviewRecord row : rows) {
            BizDocument doc = documents.selectById(row.getDocumentId());
            if (doc != null) {
                row.setDocumentName(doc.getName());
                row.setExternalNo(doc.getExternalNo());
            }
        }
        return recordViews(rows);
    }

    @Transactional
    public Map<String, Object> addManualRecord(long documentId, String result, String summary) {
        BizDocument doc = require(documentId);
        String verdict = result == null ? "PASS" : result.trim().toUpperCase();
        if (!verdict.equals("PASS") && !verdict.equals("RED") && !verdict.equals("YELLOW")) {
            throw new IllegalArgumentException("审核结果只接受绿、红、黄");
        }
        ReviewRecord row = new ReviewRecord();
        row.setDocumentId(doc.getId());
        row.setReviewType("manual");
        row.setResult(verdict);
        row.setSummary(blankToNull(summary));
        row.setSourceRef("manual:" + doc.getId() + ":" + System.currentTimeMillis());
        row.setCreatedAt(LocalDateTime.now());
        row.setDocumentName(doc.getName());
        row.setExternalNo(doc.getExternalNo());
        records.insert(row);
        return recordViews(List.of(row)).get(0);
    }

    @Override
    @Transactional
    public void record(String reviewType, String externalNo, String name, String scenario,
                       String reviewText, String result, String summary, String sourceRef) {
        if (externalNo == null || externalNo.isBlank() || sourceRef == null || sourceRef.isBlank()) {
            return;
        }
        Long existing = records.selectCount(new LambdaQueryWrapper<ReviewRecord>()
                .eq(ReviewRecord::getSourceRef, sourceRef));
        if (existing != null && existing > 0) {
            return;
        }
        BizDocument doc = documents.selectOne(new LambdaQueryWrapper<BizDocument>()
                .eq(BizDocument::getExternalNo, externalNo));
        if (doc == null) {
            doc = new BizDocument();
            doc.setExternalNo(externalNo);
            doc.setName(name == null || name.isBlank() ? externalNo : name.trim());
            doc.setReviewText(blankToNull(reviewText));
            doc.setScenario(blankToNull(scenario));
            doc.setLibraryId(catalog.place(doc.getScenario()));
            doc.setOrigin(reviewType == null ? "precheck" : reviewType);
            doc.setStage("process");
            doc.setCreatedAt(LocalDateTime.now());
            documents.insert(doc);
        }
        ReviewRecord row = new ReviewRecord();
        row.setDocumentId(doc.getId());
        row.setReviewType(reviewType);
        row.setResult(result);
        row.setSummary(blankToNull(summary));
        row.setSourceRef(sourceRef);
        row.setCreatedAt(LocalDateTime.now());
        records.insert(row);
    }

    private BizDocument require(long id) {
        BizDocument doc = documents.selectById(id);
        if (doc == null) {
            throw new IllegalArgumentException("单据不存在");
        }
        return doc;
    }

    private Map<String, Object> brief(BizDocument doc, Map<Long, String> libraryNames) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", doc.getId());
        view.put("externalNo", doc.getExternalNo());
        view.put("name", doc.getName());
        view.put("scenario", doc.getScenario());
        view.put("libraryId", doc.getLibraryId());
        view.put("libraryName", doc.getLibraryId() == null ? null : libraryNames.get(doc.getLibraryId()));
        view.put("origin", doc.getOrigin());
        view.put("stage", doc.getStage());
        view.put("createdAt", doc.getCreatedAt());
        Long fileCount = files.selectCount(new LambdaQueryWrapper<BizDocumentFile>()
                .eq(BizDocumentFile::getDocumentId, doc.getId()));
        view.put("fileCount", fileCount == null ? 0 : fileCount);
        ReviewRecord latest = records.selectOne(new LambdaQueryWrapper<ReviewRecord>()
                .eq(ReviewRecord::getDocumentId, doc.getId())
                .orderByDesc(ReviewRecord::getId)
                .last("limit 1"));
        view.put("latestType", latest == null ? null : latest.getReviewType());
        view.put("latestResult", latest == null ? null : latest.getResult());
        return view;
    }

    private List<Map<String, Object>> fileViews(long documentId) {
        return files.selectList(new LambdaQueryWrapper<BizDocumentFile>()
                        .eq(BizDocumentFile::getDocumentId, documentId)
                        .orderByDesc(BizDocumentFile::getId))
                .stream().map(this::fileView).toList();
    }

    private Map<String, Object> fileView(BizDocumentFile row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("fileName", row.getFileName());
        view.put("contentType", row.getContentType());
        view.put("sizeBytes", row.getSizeBytes());
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    private List<Map<String, Object>> recordViews(List<ReviewRecord> rows) {
        return rows.stream().map(row -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", row.getId());
            view.put("documentId", row.getDocumentId());
            view.put("documentName", row.getDocumentName());
            view.put("externalNo", row.getExternalNo());
            view.put("reviewType", row.getReviewType());
            view.put("result", row.getResult());
            view.put("summary", row.getSummary());
            view.put("createdAt", row.getCreatedAt());
            return view;
        }).toList();
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        String ext = name.substring(dot + 1).replaceAll("[^A-Za-z0-9]", "");
        if (ext.isEmpty() || ext.length() > 8) {
            return "";
        }
        return "." + ext.toLowerCase();
    }
}
