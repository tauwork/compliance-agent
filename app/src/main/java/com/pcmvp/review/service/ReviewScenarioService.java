package com.pcmvp.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.PolicyLibrary;
import com.pcmvp.policy.mapper.PolicyLibraryMapper;
import com.pcmvp.review.domain.ReviewScenario;
import com.pcmvp.review.domain.ReviewScenarioLibrary;
import com.pcmvp.review.domain.ReviewScenarioRule;
import com.pcmvp.review.mapper.ReviewScenarioLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioMapper;
import com.pcmvp.review.mapper.ReviewScenarioRuleMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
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
    private final ReviewScenarioRuleMapper scenarioRules;
    private final PolicyLibraryMapper libraries;
    private final RuleMapper rules;

    public ReviewScenarioService(ReviewScenarioMapper scenarios, ReviewScenarioLibraryMapper scenarioLibraries,
                                 ReviewScenarioRuleMapper scenarioRules, PolicyLibraryMapper libraries,
                                 RuleMapper rules) {
        this.scenarios = scenarios;
        this.scenarioLibraries = scenarioLibraries;
        this.scenarioRules = scenarioRules;
        this.libraries = libraries;
        this.rules = rules;
    }

    public Map<String, Object> overview() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("libraries", libraries.selectList(new LambdaQueryWrapper<PolicyLibrary>()
                .orderByAsc(PolicyLibrary::getId)).stream().map(this::libraryBrief).toList());
        out.put("rules", rules.selectList(new LambdaQueryWrapper<Rule>()
                .ne(Rule::getStatus, "rejected")
                .orderByAsc(Rule::getScenario)
                .orderByAsc(Rule::getCode)).stream().map(this::ruleBrief).toList());
        out.put("scenarios", scenarios.selectList(new LambdaQueryWrapper<ReviewScenario>()
                .orderByAsc(ReviewScenario::getId)).stream().map(this::view).toList());
        return out;
    }

    /** 单据详情：不限场景，加上与单据类型一致的场景。 */
    public List<Map<String, Object>> matching(String docType) {
        return scenarios.selectList(new LambdaQueryWrapper<ReviewScenario>().orderByAsc(ReviewScenario::getId))
                .stream()
                .filter(row -> row.getDocType() == null || row.getDocType().isBlank()
                        || row.getDocType().equals(docType))
                .map(this::view)
                .toList();
    }

    @Transactional
    public Map<String, Object> create(String name, String docType, String remark,
                                      List<Long> libraryIds, List<Long> ruleIds) {
        ReviewScenario row = new ReviewScenario();
        row.setName(requireName(name));
        row.setDocType(normalizeType(docType));
        row.setRemark(blankToNull(remark));
        row.setCreatedAt(LocalDateTime.now());
        scenarios.insert(row);
        replaceLinks(row.getId(), libraryIds, ruleIds);
        return view(row);
    }

    @Transactional
    public Map<String, Object> update(long id, String name, String docType, String remark,
                                      List<Long> libraryIds, List<Long> ruleIds) {
        require(id);
        scenarios.update(null, new LambdaUpdateWrapper<ReviewScenario>()
                .eq(ReviewScenario::getId, id)
                .set(ReviewScenario::getName, requireName(name))
                .set(ReviewScenario::getDocType, normalizeType(docType))
                .set(ReviewScenario::getRemark, blankToNull(remark)));
        replaceLinks(id, libraryIds, ruleIds);
        return view(require(id));
    }

    @Transactional
    public void delete(long id) {
        require(id);
        scenarios.deleteById(id);
    }

    private void replaceLinks(long scenarioId, List<Long> libraryIds, List<Long> ruleIds) {
        scenarioLibraries.delete(new LambdaQueryWrapper<ReviewScenarioLibrary>()
                .eq(ReviewScenarioLibrary::getScenarioId, scenarioId));
        scenarioRules.delete(new LambdaQueryWrapper<ReviewScenarioRule>()
                .eq(ReviewScenarioRule::getScenarioId, scenarioId));
        if (libraryIds != null) {
            for (Long libraryId : libraryIds.stream().distinct().toList()) {
                if (libraryId == null || libraries.selectById(libraryId) == null) continue;
                ReviewScenarioLibrary link = new ReviewScenarioLibrary();
                link.setScenarioId(scenarioId);
                link.setLibraryId(libraryId);
                scenarioLibraries.insert(link);
            }
        }
        if (ruleIds != null) {
            for (Long ruleId : ruleIds.stream().distinct().toList()) {
                if (ruleId == null || rules.selectById(ruleId) == null) continue;
                ReviewScenarioRule link = new ReviewScenarioRule();
                link.setScenarioId(scenarioId);
                link.setRuleId(ruleId);
                scenarioRules.insert(link);
            }
        }
    }

    private Map<String, Object> view(ReviewScenario row) {
        List<Long> libraryIds = new ArrayList<>();
        List<String> libraryNames = new ArrayList<>();
        for (ReviewScenarioLibrary link : scenarioLibraries.selectList(new LambdaQueryWrapper<ReviewScenarioLibrary>()
                .eq(ReviewScenarioLibrary::getScenarioId, row.getId()))) {
            PolicyLibrary lib = libraries.selectById(link.getLibraryId());
            if (lib == null) continue;
            libraryIds.add(lib.getId());
            libraryNames.add(lib.getName());
        }
        List<Long> ruleIds = new ArrayList<>();
        List<Map<String, Object>> ruleViews = new ArrayList<>();
        for (ReviewScenarioRule link : scenarioRules.selectList(new LambdaQueryWrapper<ReviewScenarioRule>()
                .eq(ReviewScenarioRule::getScenarioId, row.getId()))) {
            Rule rule = rules.selectById(link.getRuleId());
            if (rule == null) continue;
            ruleIds.add(rule.getId());
            ruleViews.add(ruleBrief(rule));
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("name", row.getName());
        view.put("docType", row.getDocType());
        view.put("remark", row.getRemark());
        view.put("createdAt", row.getCreatedAt());
        view.put("libraryIds", libraryIds);
        view.put("libraryNames", libraryNames);
        view.put("ruleIds", ruleIds);
        view.put("rules", ruleViews);
        return view;
    }

    private Map<String, Object> libraryBrief(PolicyLibrary lib) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", lib.getId());
        row.put("name", lib.getName());
        return row;
    }

    private Map<String, Object> ruleBrief(Rule rule) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", rule.getId());
        row.put("code", rule.getCode());
        row.put("name", rule.getName());
        row.put("severity", rule.getSeverity());
        row.put("scenario", rule.getScenario());
        row.put("status", rule.getStatus());
        return row;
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

    private static String normalizeType(String docType) {
        if (docType == null || docType.isBlank() || "all".equals(docType)) return null;
        if ("asset".equals(docType) || "guarantee".equals(docType) || "lease".equals(docType)) return docType;
        throw new IllegalArgumentException("适用单据只接受资产处置、对外担保、资产租赁，或不限");
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
