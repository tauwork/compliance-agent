package com.pcmvp.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.ontology.domain.OntologyCategory;
import com.pcmvp.ontology.domain.OntologyLibrary;
import com.pcmvp.ontology.mapper.OntologyCategoryMapper;
import com.pcmvp.ontology.mapper.OntologyLibraryMapper;
import com.pcmvp.policy.domain.PolicyCategory;
import com.pcmvp.policy.domain.PolicyLibrary;
import com.pcmvp.policy.mapper.PolicyCategoryMapper;
import com.pcmvp.policy.mapper.PolicyLibraryMapper;
import com.pcmvp.review.domain.DocumentCategory;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.domain.ReviewScenario;
import com.pcmvp.review.domain.ReviewScenarioDocumentLibrary;
import com.pcmvp.review.domain.ReviewScenarioLibrary;
import com.pcmvp.review.domain.ReviewScenarioOntology;
import com.pcmvp.review.domain.ReviewScenarioRuleSet;
import com.pcmvp.review.mapper.DocumentCategoryMapper;
import com.pcmvp.review.mapper.DocumentLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioDocumentLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioMapper;
import com.pcmvp.review.mapper.ReviewScenarioOntologyMapper;
import com.pcmvp.review.mapper.ReviewScenarioRuleSetMapper;
import com.pcmvp.rule.domain.RuleCategory;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.SegmentException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ReviewScenarioService {

    private final ReviewScenarioMapper scenarios;
    private final ReviewScenarioLibraryMapper scenarioLibraries;
    private final ReviewScenarioDocumentLibraryMapper scenarioDocuments;
    private final ReviewScenarioRuleSetMapper scenarioRuleSets;
    private final ReviewScenarioOntologyMapper scenarioOntologies;
    private final DocumentCategoryMapper documentCategories;
    private final DocumentLibraryMapper documentLibraries;
    private final PolicyCategoryMapper policyCategories;
    private final PolicyLibraryMapper policyLibraries;
    private final RuleCategoryMapper ruleCategories;
    private final RuleSetMapper ruleSets;
    private final OntologyCategoryMapper ontologyCategories;
    private final OntologyLibraryMapper ontologyLibraries;

    public ReviewScenarioService(ReviewScenarioMapper scenarios, ReviewScenarioLibraryMapper scenarioLibraries,
                                 ReviewScenarioDocumentLibraryMapper scenarioDocuments,
                                 ReviewScenarioRuleSetMapper scenarioRuleSets,
                                 ReviewScenarioOntologyMapper scenarioOntologies,
                                 DocumentCategoryMapper documentCategories, DocumentLibraryMapper documentLibraries,
                                 PolicyCategoryMapper policyCategories, PolicyLibraryMapper policyLibraries,
                                 RuleCategoryMapper ruleCategories, RuleSetMapper ruleSets,
                                 OntologyCategoryMapper ontologyCategories, OntologyLibraryMapper ontologyLibraries) {
        this.scenarios = scenarios;
        this.scenarioLibraries = scenarioLibraries;
        this.scenarioDocuments = scenarioDocuments;
        this.scenarioRuleSets = scenarioRuleSets;
        this.scenarioOntologies = scenarioOntologies;
        this.documentCategories = documentCategories;
        this.documentLibraries = documentLibraries;
        this.policyCategories = policyCategories;
        this.policyLibraries = policyLibraries;
        this.ruleCategories = ruleCategories;
        this.ruleSets = ruleSets;
        this.ontologyCategories = ontologyCategories;
        this.ontologyLibraries = ontologyLibraries;
    }

    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("documentTree", documentTree());
        out.put("knowledgeTree", knowledgeTree());
        out.put("ruleTree", ruleTree());
        out.put("ontologyTree", ontologyTree());
        out.put("scenarios", scenarios.selectList(new LambdaQueryWrapper<ReviewScenario>()
                .orderByAsc(ReviewScenario::getId)).stream().map(this::view).toList());
        return out;
    }

    /** 只返回勾选了这张单据所在单据库、且条线一致的场景。一个库都没勾的场景不参与审核。 */
    public List<Map<String, Object>> matching(Long libraryId, String leaseSegment) {
        if (libraryId == null) return List.of();
        return scenarios.selectList(new LambdaQueryWrapper<ReviewScenario>().orderByAsc(ReviewScenario::getId))
                .stream()
                .filter(row -> sameSegment(row.getLeaseSegment(), leaseSegment))
                .filter(row -> documentLibraryIds(row.getId()).contains(libraryId))
                .map(this::view)
                .toList();
    }

    @Transactional
    public Map<String, Object> create(String name, String remark, List<Long> documentLibraryIds,
                                      List<Long> libraryIds, List<Long> ruleSetIds, List<Long> ontologyLibraryIds,
                                      String leaseSegment) {
        ReviewScenario row = new ReviewScenario();
        row.setName(requireName(name));
        row.setRemark(blankToNull(remark));
        row.setLeaseSegment(normalizeSegment(leaseSegment));
        row.setCreatedAt(LocalDateTime.now());
        scenarios.insert(row);
        replaceLinks(row.getId(), row.getLeaseSegment(), documentLibraryIds, libraryIds, ruleSetIds, ontologyLibraryIds);
        return view(require(row.getId()));
    }

    @Transactional
    public Map<String, Object> update(long id, String name, String remark, List<Long> documentLibraryIds,
                                      List<Long> libraryIds, List<Long> ruleSetIds, List<Long> ontologyLibraryIds,
                                      String leaseSegment) {
        require(id);
        String segment = normalizeSegment(leaseSegment);
        scenarios.update(null, new LambdaUpdateWrapper<ReviewScenario>()
                .eq(ReviewScenario::getId, id)
                .set(ReviewScenario::getName, requireName(name))
                .set(ReviewScenario::getRemark, blankToNull(remark))
                .set(ReviewScenario::getLeaseSegment, segment));
        replaceLinks(id, segment, documentLibraryIds, libraryIds, ruleSetIds, ontologyLibraryIds);
        return view(require(id));
    }

    @Transactional
    public void delete(long id) {
        require(id);
        scenarios.deleteById(id);
    }

    /**
     * 重建场景链接。场景的业务类型由勾选的单据库决定（必须同一类型），
     * 条线与单据库、知识库、规则集、本体库全部必须一致，不允许跨条线勾选。
     */
    private void replaceLinks(long scenarioId, String scenarioSegment, List<Long> documentLibraryIds,
                              List<Long> libraryIds, List<Long> ruleSetIds, List<Long> ontologyLibraryIds) {
        scenarioDocuments.delete(new LambdaQueryWrapper<ReviewScenarioDocumentLibrary>()
                .eq(ReviewScenarioDocumentLibrary::getScenarioId, scenarioId));
        scenarioLibraries.delete(new LambdaQueryWrapper<ReviewScenarioLibrary>()
                .eq(ReviewScenarioLibrary::getScenarioId, scenarioId));
        scenarioRuleSets.delete(new LambdaQueryWrapper<ReviewScenarioRuleSet>()
                .eq(ReviewScenarioRuleSet::getScenarioId, scenarioId));
        scenarioOntologies.delete(new LambdaQueryWrapper<ReviewScenarioOntology>()
                .eq(ReviewScenarioOntology::getScenarioId, scenarioId));
        String docType = null;
        List<DocumentLibrary> docs = new ArrayList<>();
        for (Long libraryId : distinct(documentLibraryIds)) {
            DocumentLibrary lib = documentLibraries.selectById(libraryId);
            if (lib == null) continue;
            if (docType == null) {
                docType = lib.getScenario();
            } else if (!docType.equals(lib.getScenario())) {
                throw new IllegalArgumentException("一个审核场景只能勾选同一业务类型的单据库");
            }
            docs.add(lib);
        }
        if ("lease".equals(docType) && scenarioSegment == null) {
            throw SegmentException.required("租赁审核场景必须选择租赁条线（政府物业 / 集体物业）");
        }
        if (!"lease".equals(docType) && scenarioSegment != null) {
            throw SegmentException.linkMismatch("只有租赁审核场景才能设置租赁条线");
        }
        for (DocumentLibrary lib : docs) {
            requireSameSegment(scenarioSegment, lib.getLeaseSegment(), "单据库「" + lib.getName() + "」");
            ReviewScenarioDocumentLibrary link = new ReviewScenarioDocumentLibrary();
            link.setScenarioId(scenarioId);
            link.setLibraryId(lib.getId());
            scenarioDocuments.insert(link);
        }
        for (Long libraryId : distinct(libraryIds)) {
            PolicyLibrary lib = policyLibraries.selectById(libraryId);
            if (lib == null) continue;
            requireSameSegment(scenarioSegment, lib.getLeaseSegment(), "知识库「" + lib.getName() + "」");
            ReviewScenarioLibrary link = new ReviewScenarioLibrary();
            link.setScenarioId(scenarioId);
            link.setLibraryId(libraryId);
            scenarioLibraries.insert(link);
        }
        for (Long setId : distinct(ruleSetIds)) {
            RuleSet set = ruleSets.selectById(setId);
            if (set == null) continue;
            requireSameSegment(scenarioSegment, set.getLeaseSegment(), "规则集「" + set.getName() + "」");
            ReviewScenarioRuleSet link = new ReviewScenarioRuleSet();
            link.setScenarioId(scenarioId);
            link.setSetId(setId);
            scenarioRuleSets.insert(link);
        }
        for (Long libraryId : distinct(ontologyLibraryIds)) {
            OntologyLibrary lib = ontologyLibraries.selectById(libraryId);
            if (lib == null) continue;
            requireSameSegment(scenarioSegment, lib.getLeaseSegment(), "本体库「" + lib.getName() + "」");
            ReviewScenarioOntology link = new ReviewScenarioOntology();
            link.setScenarioId(scenarioId);
            link.setLibraryId(libraryId);
            scenarioOntologies.insert(link);
        }
        scenarios.update(null, new LambdaUpdateWrapper<ReviewScenario>()
                .eq(ReviewScenario::getId, scenarioId)
                .set(ReviewScenario::getDocType, docType));
    }

    private Map<String, Object> view(ReviewScenario row) {
        List<Long> documentIds = new ArrayList<>();
        List<String> documentNames = new ArrayList<>();
        for (Long id : documentLibraryIds(row.getId())) {
            DocumentLibrary lib = documentLibraries.selectById(id);
            if (lib == null) continue;
            documentIds.add(lib.getId());
            documentNames.add(lib.getName());
        }
        List<Long> libraryIds = new ArrayList<>();
        List<String> libraryNames = new ArrayList<>();
        for (ReviewScenarioLibrary link : scenarioLibraries.selectList(new LambdaQueryWrapper<ReviewScenarioLibrary>()
                .eq(ReviewScenarioLibrary::getScenarioId, row.getId()))) {
            PolicyLibrary lib = policyLibraries.selectById(link.getLibraryId());
            if (lib == null) continue;
            libraryIds.add(lib.getId());
            libraryNames.add(lib.getName());
        }
        List<Long> setIds = new ArrayList<>();
        List<String> setNames = new ArrayList<>();
        for (ReviewScenarioRuleSet link : scenarioRuleSets.selectList(new LambdaQueryWrapper<ReviewScenarioRuleSet>()
                .eq(ReviewScenarioRuleSet::getScenarioId, row.getId()))) {
            RuleSet set = ruleSets.selectById(link.getSetId());
            if (set == null) continue;
            setIds.add(set.getId());
            setNames.add(set.getName());
        }
        List<Long> ontologyIds = new ArrayList<>();
        List<String> ontologyNames = new ArrayList<>();
        for (ReviewScenarioOntology link : scenarioOntologies.selectList(new LambdaQueryWrapper<ReviewScenarioOntology>()
                .eq(ReviewScenarioOntology::getScenarioId, row.getId()))) {
            OntologyLibrary lib = ontologyLibraries.selectById(link.getLibraryId());
            if (lib == null) continue;
            ontologyIds.add(lib.getId());
            ontologyNames.add(lib.getName());
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("name", row.getName());
        view.put("remark", row.getRemark());
        view.put("docType", row.getDocType());
        view.put("leaseSegment", row.getLeaseSegment());
        view.put("createdAt", row.getCreatedAt());
        view.put("documentLibraryIds", documentIds);
        view.put("documentLibraryNames", documentNames);
        view.put("libraryIds", libraryIds);
        view.put("libraryNames", libraryNames);
        view.put("ruleSetIds", setIds);
        view.put("ruleSetNames", setNames);
        view.put("ontologyLibraryIds", ontologyIds);
        view.put("ontologyLibraryNames", ontologyNames);
        return view;
    }

    private List<Long> documentLibraryIds(long scenarioId) {
        return scenarioDocuments.selectList(new LambdaQueryWrapper<ReviewScenarioDocumentLibrary>()
                        .eq(ReviewScenarioDocumentLibrary::getScenarioId, scenarioId))
                .stream().map(ReviewScenarioDocumentLibrary::getLibraryId).toList();
    }

    private List<Map<String, Object>> documentTree() {
        return categories(documentCategories.selectList(new LambdaQueryWrapper<DocumentCategory>().orderByAsc(DocumentCategory::getId))
                .stream().map(category -> node(category.getId(), category.getName(),
                        documentLibraries.selectList(new LambdaQueryWrapper<DocumentLibrary>()
                                        .eq(DocumentLibrary::getCategoryId, category.getId())
                                        .orderByAsc(DocumentLibrary::getId))
                                .stream().map(lib -> libraryItem(lib.getId(), lib.getName(),
                                        lib.getScenario(), lib.getLeaseSegment())).toList())).toList());
    }

    private List<Map<String, Object>> knowledgeTree() {
        return policyCategories.selectList(new LambdaQueryWrapper<PolicyCategory>().orderByAsc(PolicyCategory::getId))
                .stream().map(category -> node(category.getId(), category.getName(),
                        policyLibraries.selectList(new LambdaQueryWrapper<PolicyLibrary>()
                                        .eq(PolicyLibrary::getCategoryId, category.getId())
                                        .orderByAsc(PolicyLibrary::getId))
                                .stream().map(lib -> item(lib.getId(), lib.getName(),
                                        lib.getGroupCode(), lib.getLeaseSegment())).toList())).toList();
    }

    private List<Map<String, Object>> ruleTree() {
        return ruleCategories.selectList(new LambdaQueryWrapper<RuleCategory>().orderByAsc(RuleCategory::getId))
                .stream().map(category -> node(category.getId(), category.getName(),
                        ruleSets.selectList(new LambdaQueryWrapper<RuleSet>()
                                        .eq(RuleSet::getCategoryId, category.getId())
                                        .orderByAsc(RuleSet::getId))
                                .stream().map(set -> item(set.getId(), set.getName(),
                                        set.getGroupCode(), set.getLeaseSegment())).toList())).toList();
    }

    private List<Map<String, Object>> ontologyTree() {
        return ontologyCategories.selectList(new LambdaQueryWrapper<OntologyCategory>().orderByAsc(OntologyCategory::getId))
                .stream().map(category -> node(category.getId(), category.getName(),
                        ontologyLibraries.selectList(new LambdaQueryWrapper<OntologyLibrary>()
                                        .eq(OntologyLibrary::getCategoryId, category.getId())
                                        .orderByAsc(OntologyLibrary::getId))
                                .stream().map(lib -> libraryItem(lib.getId(), lib.getName(),
                                        lib.getScenario(), lib.getLeaseSegment())).toList())).toList();
    }

    private static List<Map<String, Object>> categories(List<Map<String, Object>> nodes) {
        return nodes;
    }

    private static Map<String, Object> node(Long id, String name, List<Map<String, Object>> libraries) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("name", name);
        node.put("libraries", libraries);
        return node;
    }

    /** 知识库 / 规则集：带上分组与条线，供前端按条线过滤可勾选项。 */
    private static Map<String, Object> item(Long id, String name, String groupCode, String leaseSegment) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("name", name);
        row.put("groupCode", groupCode);
        row.put("leaseSegment", leaseSegment);
        return row;
    }

    /** 单据库 / 本体库：带上业务类型与条线，供前端按条线过滤可勾选项。 */
    private static Map<String, Object> libraryItem(Long id, String name, String scenario, String leaseSegment) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("name", name);
        row.put("scenario", scenario);
        row.put("leaseSegment", leaseSegment);
        return row;
    }

    private static String normalizeSegment(String leaseSegment) {
        LeaseSegment segment = LeaseSegment.parse(leaseSegment);
        return segment == null ? null : segment.name();
    }

    private static boolean sameSegment(String left, String right) {
        return (left == null ? "" : left).equals(right == null ? "" : right);
    }

    private static void requireSameSegment(String scenarioSegment, String targetSegment, String label) {
        if (!sameSegment(scenarioSegment, targetSegment)) {
            throw SegmentException.linkMismatch("审核场景条线与" + label + "条线不一致，不能跨条线勾选");
        }
    }

    private static List<Long> distinct(List<Long> ids) {
        if (ids == null) return List.of();
        return ids.stream().filter(id -> id != null).distinct().toList();
    }

    private ReviewScenario require(long id) {
        ReviewScenario row = scenarios.selectById(id);
        if (row == null) throw new IllegalArgumentException("审核场景不存在");
        return row;
    }

    private static String requireName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("请填写场景名称");
        if (trimmed.length() > 128) throw new IllegalArgumentException("场景名称不能超过 128 字");
        return trimmed;
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
