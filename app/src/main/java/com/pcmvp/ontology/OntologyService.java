package com.pcmvp.ontology;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.ontology.domain.OntologyCategory;
import com.pcmvp.ontology.domain.OntologyLibrary;
import com.pcmvp.ontology.domain.OntologyPlacement;
import com.pcmvp.ontology.mapper.OntologyCategoryMapper;
import com.pcmvp.ontology.mapper.OntologyLibraryMapper;
import com.pcmvp.ontology.mapper.OntologyPlacementMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.SegmentException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OntologyService {

    private final JdbcTemplate jdbc;
    private final OntologyCategoryMapper categories;
    private final OntologyLibraryMapper libraries;
    private final OntologyPlacementMapper placements;

    public OntologyService(JdbcTemplate jdbc, OntologyCategoryMapper categories, OntologyLibraryMapper libraries,
                           OntologyPlacementMapper placements) {
        this.jdbc = jdbc;
        this.categories = categories;
        this.libraries = libraries;
        this.placements = placements;
    }

    public List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                SELECT o.id, o.description, o.dept, o.threshold, o.deadline,
                       c.clause_no AS "clauseNo", p.title AS "policyTitle",
                       coalesce(ol.name, l.name, '未归类') AS "libraryName",
                       op.library_id AS "libraryId",
                       string_agg(DISTINCT nullif(cp.biz_stage, ''), '、') AS stages,
                       string_agg(DISTINCT nullif(cp.check_mode, ''), '、') AS modes,
                       string_agg(DISTINCT nullif(cp.bind_fields, ''), '、') AS fields
                FROM obligation o
                LEFT JOIN clause c ON c.id = o.clause_id
                LEFT JOIN policy p ON p.id = c.policy_id
                LEFT JOIN policy_library l ON l.id = p.library_id
                LEFT JOIN ontology_placement op ON op.obligation_id = o.id
                LEFT JOIN ontology_library ol ON ol.id = op.library_id
                LEFT JOIN control_point cp ON cp.obligation_id = o.id
                GROUP BY o.id, o.description, o.dept, o.threshold, o.deadline,
                         c.clause_no, p.title, l.name, ol.name, op.library_id
                ORDER BY ol.name NULLS LAST, o.id
                """);
    }

    public List<Map<String, Object>> tree() {
        List<OntologyPlacement> placed = placements.selectList(null);
        List<Map<String, Object>> out = new ArrayList<>();
        for (OntologyCategory category : categories.selectList(
                new LambdaQueryWrapper<OntologyCategory>().orderByAsc(OntologyCategory::getId))) {
            List<Map<String, Object>> libs = new ArrayList<>();
            for (OntologyLibrary lib : libraries.selectList(new LambdaQueryWrapper<OntologyLibrary>()
                    .eq(OntologyLibrary::getCategoryId, category.getId())
                    .orderByAsc(OntologyLibrary::getId))) {
                long count = placed.stream().filter(row -> lib.getId().equals(row.getLibraryId())).count();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", lib.getId());
                item.put("name", lib.getName());
                item.put("description", lib.getDescription());
                item.put("scenario", lib.getScenario());
                item.put("leaseSegment", lib.getLeaseSegment());
                item.put("itemCount", count);
                libs.add(item);
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", category.getId());
            node.put("name", category.getName());
            node.put("libraries", libs);
            out.add(node);
        }
        return out;
    }

    @Transactional
    public OntologyCategory createCategory(String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类名称必填");
        }
        OntologyCategory category = new OntologyCategory();
        category.setName(name.trim());
        category.setCreatedAt(LocalDateTime.now());
        categories.insert(category);
        return category;
    }

    @Transactional
    public OntologyCategory renameCategory(Long id, String name) {
        OntologyCategory category = categories.selectById(id);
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
        List<Long> libraryIds = libraries.selectList(new LambdaQueryWrapper<OntologyLibrary>()
                        .eq(OntologyLibrary::getCategoryId, id))
                .stream().map(OntologyLibrary::getId).toList();
        if (!libraryIds.isEmpty()) {
            OntologyLibrary fallback = libraries.selectOne(new LambdaQueryWrapper<OntologyLibrary>()
                    .eq(OntologyLibrary::getName, "未归集")
                    .notIn(OntologyLibrary::getId, libraryIds)
                    .orderByAsc(OntologyLibrary::getId)
                    .last("LIMIT 1"));
            if (fallback == null) {
                placements.delete(new LambdaQueryWrapper<OntologyPlacement>().in(OntologyPlacement::getLibraryId, libraryIds));
            } else {
                placements.update(null, new LambdaUpdateWrapper<OntologyPlacement>()
                        .in(OntologyPlacement::getLibraryId, libraryIds)
                        .set(OntologyPlacement::getLibraryId, fallback.getId()));
            }
            libraries.delete(new LambdaQueryWrapper<OntologyLibrary>().eq(OntologyLibrary::getCategoryId, id));
        }
        categories.deleteById(id);
    }

    @Transactional
    public OntologyLibrary createLibrary(Long categoryId, String name, String description,
                                         String scenario, String leaseSegment) {
        if (categoryId == null || categories.selectById(categoryId) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类不存在");
        }
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "本体库名称必填");
        }
        String business = scenario == null || scenario.isBlank() ? null : scenario.trim();
        LeaseSegment segment = LeaseSegment.parse(leaseSegment);
        if ("lease".equals(business) && segment == null) {
            throw SegmentException.required("租赁本体库必须选择租赁条线（政府物业 / 集体物业）");
        }
        if (!"lease".equals(business) && segment != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非租赁本体库不能设置租赁条线");
        }
        OntologyLibrary lib = new OntologyLibrary();
        lib.setCategoryId(categoryId);
        lib.setName(name.trim());
        lib.setDescription(description);
        lib.setScenario(business);
        lib.setLeaseSegment(segment == null ? null : segment.name());
        lib.setCreatedAt(LocalDateTime.now());
        libraries.insert(lib);
        return lib;
    }
}
