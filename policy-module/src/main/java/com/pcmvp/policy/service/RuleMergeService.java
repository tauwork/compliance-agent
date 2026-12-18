package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.service.ContentEquivalence;
import com.pcmvp.rule.service.RuleMergeKey;
import com.pcmvp.rule.service.RuleReviewPolicy;
import com.pcmvp.rule.service.RuleStrictness;
import com.pcmvp.rule.service.RuleStrictness.Relation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 最小规则合并：公共规则按同一义务合并，公司规则作为覆盖层。
 *
 * <p>不读取政策标题、文号、条款号、规则 code 或具体阈值来判断类型。
 * 类型来自 policy.owner_company_key；家族键来自场景/条款标题阶段/DSL 维度；
 * 严格度来自 RuleStrictness 的条件覆盖比较。
 */
@Service
public class RuleMergeService {

    private static final Logger log = LoggerFactory.getLogger(RuleMergeService.class);

    private final RuleMapper rules;
    private final RuleSourceMapper sources;
    private final ClauseMapper clauses;
    private final PolicyMapper policies;
    @Autowired(required = false)
    private ContentEquivalence contentEquivalence;

    public RuleMergeService(RuleMapper rules, RuleSourceMapper sources,
                            ClauseMapper clauses, PolicyMapper policies) {
        this.rules = rules;
        this.sources = sources;
        this.clauses = clauses;
        this.policies = policies;
    }

    /** 测试/非 Spring 场景可显式注入内容等价判定；生产由 Spring 注入。 */
    void setContentEquivalence(ContentEquivalence contentEquivalence) {
        this.contentEquivalence = contentEquivalence;
    }

    /** 只读预览：返回合并计划，不改库。 */
    public List<Map<String, Object>> preview(String scenario) {
        return buildPlans(load(scenario), false);
    }

    /** 分项应用：只执行用户选中的公共分支和公司规则。 */
    @Transactional
    public Map<String, Object> apply(RuleMergeRequest request) {
        if (request == null || request.scenario() == null || request.scenario().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少合并场景");
        }
        List<RuleMergeRequest.Selection> selections = request.selections() == null
                ? List.of() : request.selections();
        if (selections.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要合并的分支或公司规则");
        }
        boolean dryRun = Boolean.TRUE.equals(request.dryRun());
        List<Ctx> contexts = load(request.scenario());
        List<Map<String, Object>> plans = buildPlans(contexts, true);
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        for (Map<String, Object> plan : plans) {
            byKey.put(String.valueOf(plan.get("mergeKey")), plan);
        }

        Map<String, Set<String>> selectedBranches = new LinkedHashMap<>();
        Map<String, Set<Long>> selectedCompanyRules = new LinkedHashMap<>();
        for (RuleMergeRequest.Selection selection : selections) {
            if (selection == null || selection.mergeKey() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "选择项缺少合并键");
            }
            Map<String, Object> plan = byKey.get(selection.mergeKey());
            if (plan == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "合并预览已变化，请刷新后重试：" + selection.mergeKey());
            }
            String type = selection.type() == null ? "" : selection.type();
            if ("PUBLIC_BRANCH".equals(type)) {
                if (selection.branchKey() == null || selection.branchKey().isBlank()
                        || findBranch(plan, selection.branchKey()) == null) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "公共分支已变化，请刷新后重试：" + selection.branchKey());
                }
                selectedBranches.computeIfAbsent(selection.mergeKey(), k -> new LinkedHashSet<>())
                        .add(selection.branchKey());
            } else if ("COMPANY_RULE".equals(type)) {
                if (selection.ruleId() == null || findCompanyRule(plan, selection.ruleId()) == null) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "公司规则已变化，请刷新后重试：" + selection.ruleId());
                }
                selectedCompanyRules.computeIfAbsent(selection.mergeKey(), k -> new LinkedHashSet<>())
                        .add(selection.ruleId());
            } else {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的选择类型：" + type);
            }
        }

        int branchCount = selectedBranches.values().stream().mapToInt(Set::size).sum();
        int companyCount = selectedCompanyRules.values().stream().mapToInt(Set::size).sum();
        if (dryRun) {
            Map<String, Object> out = summary(contexts, plans);
            out.put("dryRun", true);
            out.put("requested", selections.size());
            out.put("appliedBranches", branchCount);
            out.put("appliedCompanyRules", companyCount);
            return out;
        }

        int changed = 0;
        for (Map<String, Object> plan : plans) {
            String key = String.valueOf(plan.get("mergeKey"));
            Set<String> branchKeys = selectedBranches.getOrDefault(key, Set.of());
            Set<Long> companyRuleIds = selectedCompanyRules.getOrDefault(key, Set.of());
            if (branchKeys.isEmpty() && companyRuleIds.isEmpty()) continue;
            changed += persistPlan(plan, branchKeys, companyRuleIds);
        }
        Map<String, Object> out = summary(contexts, plans);
        out.put("dryRun", false);
        out.put("requested", selections.size());
        out.put("appliedBranches", branchCount);
        out.put("appliedCompanyRules", companyCount);
        out.put("changed", changed);
        log.info("rule merge applied scenario={} branches={} companyRules={} changed={}",
                request.scenario(), branchCount, companyCount, changed);
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> findBranch(Map<String, Object> plan, String branchKey) {
        List<Map<String, Object>> branches = (List<Map<String, Object>>) plan.get("publicBranches");
        if (branches == null) return null;
        for (Map<String, Object> branch : branches) {
            if (branchKey.equals(String.valueOf(branch.get("branchKey")))) return branch;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> findCompanyRule(Map<String, Object> plan, Long ruleId) {
        List<Map<String, Object>> companies = (List<Map<String, Object>>) plan.get("companyBranches");
        if (companies == null) return null;
        for (Map<String, Object> company : companies) {
            List<Map<String, Object>> rows = (List<Map<String, Object>>) company.get("rules");
            if (rows == null) continue;
            for (Map<String, Object> row : rows) {
                Map<String, Object> rule = (Map<String, Object>) row.get("rule");
                if (rule != null && String.valueOf(rule.get("id")).equals(String.valueOf(ruleId))) {
                    return row;
                }
            }
        }
        return null;
    }

    private List<Ctx> load(String scenario) {
        LambdaQueryWrapper<Rule> q = new LambdaQueryWrapper<Rule>()
                .eq(Rule::getStatus, "published")
                .eq(Rule::getEnabled, true)
                .orderByAsc(Rule::getId);
        if (scenario != null && !scenario.isBlank()) {
            q.eq(Rule::getScenario, scenario);
        }
        List<Rule> list = rules.selectList(q);
        List<Ctx> out = new ArrayList<>();
        for (Rule rule : list) {
            if (rule.getClauseId() == null) continue;
            Clause clause = clauses.selectById(rule.getClauseId());
            if (clause == null) continue;
            Policy policy = policies.selectById(clause.getPolicyId());
            String owner = firstNonBlank(rule.getOwnerCompanyKey(), policy == null ? null : policy.getOwnerCompanyKey());
            String tier = firstNonBlank(rule.getTier(), RuleMergeKey.tier(owner));
            // 阶段只取条款标题：正文常包含“合同/评估/备案”等词，会把招租门槛误归到别的阶段。
            String stageText = clause.getTitle() == null || clause.getTitle().isBlank()
                    ? (clause.getContent() == null ? "" : clause.getContent()) : clause.getTitle();
            String family = RuleMergeKey.familyKey(rule.getScenario(), stageText, rule.getDsl(), rule.getReviewRequired());
            List<RuleSource> ruleSources = sources.selectList(new LambdaQueryWrapper<RuleSource>()
                    .eq(RuleSource::getRuleId, rule.getId())
                    .orderByAsc(RuleSource::getId));
            out.add(new Ctx(rule, clause, policy, owner, tier, family,
                    planKey(rule.getLeaseSegment(), family),
                    RuleMergeKey.conditionDimension(rule.getDsl()),
                    RuleMergeKey.conditionKey(rule.getDsl()), ruleSources));
        }
        return out;
    }

    /** 合并家族键前加条线：政府规则和集体规则不会出现在同一个合并计划里。 */
    private static String planKey(String leaseSegment, String familyKey) {
        return leaseSegment == null || leaseSegment.isBlank()
                ? familyKey : leaseSegment + "|" + familyKey;
    }

    private List<Map<String, Object>> buildPlans(List<Ctx> rawContexts, boolean forApply) {
        prefetchEquivalence(rawContexts);
        List<Ctx> contexts = canonicalizeMaterials(rawContexts);
        Map<String, List<Ctx>> byFamily = contexts.stream().collect(Collectors.groupingBy(
                Ctx::planKey, LinkedHashMap::new, Collectors.toList()));
        List<Map<String, Object>> plans = new ArrayList<>();
        for (Map.Entry<String, List<Ctx>> entry : byFamily.entrySet()) {
            List<Ctx> publicRules = entry.getValue().stream()
                    .filter(c -> RuleMergeKey.PUBLIC.equals(c.tier())).toList();
            Map<String, List<Ctx>> companyRules = entry.getValue().stream()
                    .filter(c -> RuleMergeKey.COMPANY.equals(c.tier()) && c.ownerKey() != null)
                    .collect(Collectors.groupingBy(Ctx::ownerKey, LinkedHashMap::new, Collectors.toList()));

            Map<String, Object> plan = new LinkedHashMap<>();
            plan.put("mergeKey", entry.getKey());
            plan.put("leaseSegment", entry.getValue().get(0).rule().getLeaseSegment());
            plan.put("stage", stageOf(entry.getValue().get(0).familyKey()));
            plan.put("publicBranches", branchPlans(publicRules));
            List<Map<String, Object>> companyPlans = new ArrayList<>();
            for (Map.Entry<String, List<Ctx>> company : companyRules.entrySet()) {
                companyPlans.add(companyPlan(company.getKey(), company.getValue(), publicRules));
            }
            plan.put("companyBranches", companyPlans);
            plans.add(plan);
        }
        return plans;
    }

    private List<Map<String, Object>> branchPlans(List<Ctx> list) {
        Map<String, List<Ctx>> byDimension = list.stream().collect(Collectors.groupingBy(
                Ctx::dimension, LinkedHashMap::new, Collectors.toList()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, List<Ctx>> entry : byDimension.entrySet()) {
            List<Ctx> winners = winners(entry.getValue());
            Map<String, Object> branch = new LinkedHashMap<>();
            branch.put("branchKey", entry.getKey());
            branch.put("dimension", entry.getKey());
            branch.put("winners", winners.stream().map(this::brief).toList());
            List<String> winnerCodes = winners.stream().map(c -> c.rule().getCode()).toList();
            branch.put("rules", entry.getValue().stream().map(c -> {
                Map<String, Object> m = brief(c);
                m.put("relation", relationToWinner(c, winners));
                // 预览阶段就给出每个 loser 具体并入哪条 winner，前端才能按“保留 + 并入”成组展示。
                if (!winnerCodes.contains(c.rule().getCode())) {
                    Ctx target = bestWinnerFor(c, winners);
                    m.put("targetCode", target.rule().getCode());
                    m.put("targetId", target.rule().getId());
                    m.put("targetName", target.rule().getName());
                }
                return m;
            }).toList());
            out.add(branch);
        }
        return out;
    }

    private Map<String, Object> companyPlan(String owner, List<Ctx> companyRules, List<Ctx> publicRules) {
        Map<String, List<Ctx>> publicByDimension = publicRules.stream().collect(Collectors.groupingBy(
                Ctx::dimension, LinkedHashMap::new, Collectors.toList()));
        List<Ctx> companyWinners = winners(companyRules);
        Set<Long> companyWinnerIds = companyWinners.stream()
                .map(c -> c.rule().getId()).collect(Collectors.toSet());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Ctx company : companyRules) {
            List<Ctx> baselines = publicByDimension.getOrDefault(company.dimension(), List.of());
            List<Ctx> winners = winners(baselines);
            Relation relation = relationToBaselines(company, winners);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rule", brief(company));
            row.put("baseline", winners.stream().map(this::brief).toList());
            row.put("relation", winners.isEmpty() ? "NO_BASELINE" : relation.name());
            // 同层合并关系：公司规则只在同 owner 池内比较，与公共基线的关系仅做治理展示。
            boolean companyWinner = companyWinnerIds.contains(company.rule().getId());
            row.put("companyWinner", companyWinner);
            if (companyWinner) {
                row.put("companyRelation", "EQUAL");
            } else {
                Ctx target = bestWinnerFor(company, companyWinners);
                row.put("companyRelation", compare(company, target).name());
                row.put("targetCode", target.rule().getCode());
                row.put("targetId", target.rule().getId());
                row.put("targetName", target.rule().getName());
            }
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ownerCompanyKey", owner);
        out.put("rules", rows);
        return out;
    }

    private int persistPlan(Map<String, Object> plan, Set<String> selectedBranches,
                            Set<Long> selectedCompanyRules) {
        int changed = 0;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> publicBranches = (List<Map<String, Object>>) plan.get("publicBranches");
        Map<String, Ctx> byCode = new LinkedHashMap<>();
        for (Ctx c : loadByFamily((String) plan.get("mergeKey"))) {
            byCode.put(c.rule().getCode(), c);
        }
        // 公共：同一维度只留最严；不同维度保留为分支
        int branchNo = 1;
        for (Map<String, Object> branch : publicBranches) {
            if (!selectedBranches.contains(String.valueOf(branch.get("branchKey")))) continue;
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> winners = (List<Map<String, Object>>) branch.get("winners");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> all = (List<Map<String, Object>>) branch.get("rules");
            if (winners.isEmpty()) continue;
            List<Ctx> winnerCtx = winners.stream()
                    .map(m -> byCode.get(String.valueOf(m.get("code"))))
                    .filter(Objects::nonNull).toList();
            if (winnerCtx.isEmpty()) continue;
            // 不可比较的分支可以同时是 winner，必须各自保留，不能互相合并。
            for (Ctx winner : winnerCtx) {
                setFamily(winner.rule(), (String) plan.get("mergeKey"), branchNo++,
                        RuleMergeKey.PUBLIC, null, true, null);
                changed += update(winner.rule());
                markPrimary(winner.rule());
            }
            Set<Long> winnerIds = winnerCtx.stream().map(c -> c.rule().getId()).collect(Collectors.toSet());
            for (Map<String, Object> row : all) {
                Ctx loser = byCode.get(String.valueOf(row.get("code")));
                if (loser == null || winnerIds.contains(loser.rule().getId())) continue;
                Ctx target = bestWinnerFor(loser, winnerCtx);
                Relation relation = compare(loser, target);
                setFamily(loser.rule(), (String) plan.get("mergeKey"), branchNo++,
                        RuleMergeKey.PUBLIC, null, false, target.rule().getId());
                changed += update(loser.rule());
                changed += copySources(loser.rule(), target.rule(), "INCLUDED", relation.name());
            }
        }
        // 公司：只允许同公司同层合并；与公共基线的关系只做治理展示，不产生跨层 mergedInto。
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> companyBranches = (List<Map<String, Object>>) plan.get("companyBranches");
        for (Map<String, Object> companyPlan : companyBranches) {
            String owner = String.valueOf(companyPlan.get("ownerCompanyKey"));
            List<Ctx> companyPool = byCode.values().stream()
                    .filter(c -> RuleMergeKey.COMPANY.equals(c.tier()) && Objects.equals(owner, c.ownerKey()))
                    .sorted(Comparator.comparingLong(c -> id(c)))
                    .toList();
            List<Ctx> companyWinners = winners(companyPool);
            Set<Long> winnerIds = companyWinners.stream().map(c -> c.rule().getId()).collect(Collectors.toSet());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = (List<Map<String, Object>>) companyPlan.get("rules");
            for (Map<String, Object> row : rows) {
                @SuppressWarnings("unchecked")
                Map<String, Object> ruleMap = (Map<String, Object>) row.get("rule");
                Ctx company = byCode.get(String.valueOf(ruleMap.get("code")));
                if (company == null || !selectedCompanyRules.contains(company.rule().getId())) continue;
                if (winnerIds.contains(company.rule().getId())) {
                    setFamily(company.rule(), (String) plan.get("mergeKey"),
                            company.rule().getBranchNo() == null ? 1 : company.rule().getBranchNo(),
                            RuleMergeKey.COMPANY, owner, true, null);
                    changed += update(company.rule());
                    markPrimary(company.rule());
                } else {
                    Ctx target = bestWinnerFor(company, companyWinners);
                    Relation relation = compare(company, target);
                    setFamily(company.rule(), (String) plan.get("mergeKey"),
                            company.rule().getBranchNo() == null ? 1 : company.rule().getBranchNo(),
                            RuleMergeKey.COMPANY, owner, false, target.rule().getId());
                    changed += update(company.rule());
                    changed += copySources(company.rule(), target.rule(), "INCLUDED", relation.name());
                }
            }
        }
        return changed;
    }

    private List<Ctx> loadByFamily(String mergeKey) {
        // 轻量重查：只用于持久化时按 code 定位；避免把上下文跨事务缓存。
        return load(null).stream().filter(c -> Objects.equals(c.planKey(), mergeKey)).toList();
    }

    private void setFamily(Rule rule, String mergeKey, int branchNo, String tier,
                           String owner, boolean effective, Long mergedInto) {
        rule.setMergeKey(mergeKey);
        rule.setBranchNo(branchNo);
        rule.setTier(tier);
        rule.setOwnerCompanyKey(owner);
        rule.setEffective(effective);
        rule.setMergedInto(mergedInto);
        rule.touch();
    }

    private int update(Rule rule) {
        rules.updateById(rule);
        return 1;
    }

    private void markPrimary(Rule rule) {
        List<RuleSource> list = sources.selectList(new LambdaQueryWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, rule.getId()));
        if (list.isEmpty()) {
            RuleSource fallback = fallbackSource(rule, rule, "PRIMARY", null);
            if (fallback != null) {
                fallback.setCheckHint(resolvedHint(rule, rule.getCheckHint()));
                sources.insert(fallback);
            }
            return;
        }
        for (RuleSource source : list) {
            if (source.getSourceRole() == null || source.getSourceRole().isBlank()) {
                source.setSourceRole("PRIMARY");
                sources.updateById(source);
            }
        }
    }

    private int copySources(Rule from, Rule to, String role, String relation) {
        List<RuleSource> list = sources.selectList(new LambdaQueryWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, from.getId()));
        if (list.isEmpty()) {
            RuleSource fallback = fallbackSource(from, to, role, relation);
            if (fallback != null) {
                fallback.setCheckHint(resolvedHint(to, from.getCheckHint()));
                sources.insert(fallback);
                return 1;
            }
            return 0;
        }
        String targetHint = RuleReviewPolicy.requiresReview(to.getReviewRequired()) ? firstHint(to.getId()) : null;
        int copied = 0;
        for (RuleSource source : list) {
            LambdaQueryWrapper<RuleSource> existsQuery = new LambdaQueryWrapper<RuleSource>()
                    .eq(RuleSource::getRuleId, to.getId())
                    .eq(RuleSource::getPolicyId, source.getPolicyId())
                    .eq(RuleSource::getClauseId, source.getClauseId());
            if (source.getQuote() == null) {
                existsQuery.isNull(RuleSource::getQuote);
            } else {
                existsQuery.eq(RuleSource::getQuote, source.getQuote());
            }
            Long exists = sources.selectCount(existsQuery);
            if (exists != null && exists > 0) continue;
            RuleSource copy = copyOf(source);
            copy.setRuleId(to.getId());
            copy.setSourceRole(role);
            copy.setRelation(relation);
            String candidate = source.getCheckHint() != null && !source.getCheckHint().isBlank()
                    ? source.getCheckHint() : targetHint;
            copy.setCheckHint(resolvedHint(to, candidate));
            copy.setCreatedAt(LocalDateTime.now());
            sources.insert(copy);
            copied++;
        }
        return copied;
    }

    private RuleSource fallbackSource(Rule from, Rule to, String role, String relation) {
        if (from.getClauseId() == null) return null;
        Clause clause = clauses.selectById(from.getClauseId());
        if (clause == null) return null;
        Policy policy = policies.selectById(clause.getPolicyId());
        RuleSource source = new RuleSource();
        source.setRuleId(to.getId());
        source.setPolicyId(clause.getPolicyId());
        source.setPolicyTitle(policy == null ? null : policy.getTitle());
        source.setClauseId(clause.getId());
        source.setClauseKey(clause.getClauseKey());
        source.setClauseNo(clause.getClauseNo());
        source.setChapterPath(clause.getPath());
        source.setQuote(clause.getContent());
        source.setSourceRole(role);
        source.setRelation(relation);
        source.setGenerationMode("merge");
        source.setCreatedAt(LocalDateTime.now());
        return source;
    }

    private String firstHint(Long ruleId) {
        if (ruleId == null) return null;
        List<RuleSource> list = sources.selectList(new LambdaQueryWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, ruleId)
                .orderByAsc(RuleSource::getId));
        if (list == null) return null;
        for (RuleSource source : list) {
            if (source.getCheckHint() != null && !source.getCheckHint().isBlank()) {
                return source.getCheckHint();
            }
        }
        return null;
    }

    /** 合并时需人工复核规则的 checkHint 不得丢失：优先来源提示，其次目标已有提示，最后给可执行默认提示；确定违规清空。 */
    private String resolvedHint(Rule to, String candidate) {
        if (!RuleReviewPolicy.requiresReview(to.getReviewRequired())) return null;
        String hint = candidate != null && !candidate.isBlank() ? candidate : firstHint(to.getId());
        if (hint == null || hint.isBlank()) {
            String name = to.getName() == null || to.getName().isBlank() ? "该规则" : to.getName();
            hint = "命中本规则时需人工复核：请核实单据是否实际违反「" + name + "」";
        }
        return RuleReviewPolicy.normalizeHint(to.getReviewRequired(), hint);
    }

    private RuleSource copyOf(RuleSource source) {
        RuleSource copy = new RuleSource();
        copy.setPolicyId(source.getPolicyId());
        copy.setPolicyTitle(source.getPolicyTitle());
        copy.setClauseId(source.getClauseId());
        copy.setClauseKey(source.getClauseKey());
        copy.setClauseNo(source.getClauseNo());
        copy.setChapterPath(source.getChapterPath());
        copy.setDomain(source.getDomain());
        copy.setPageNo(source.getPageNo());
        copy.setLineNo(source.getLineNo());
        copy.setCharStart(source.getCharStart());
        copy.setCharEnd(source.getCharEnd());
        copy.setQuote(source.getQuote());
        copy.setEvidenceQuote(source.getEvidenceQuote());
        copy.setEvidenceMatched(source.getEvidenceMatched());
        copy.setCheckHint(source.getCheckHint());
        copy.setSourceFileId(source.getSourceFileId());
        copy.setContentHash(source.getContentHash());
        copy.setGenerationMode(source.getGenerationMode());
        copy.setPromptVersion(source.getPromptVersion());
        return copy;
    }

    private List<Ctx> winners(List<Ctx> list) {
        List<Ctx> out = new ArrayList<>();
        for (Ctx candidate : list) {
            boolean dominated = false;
            for (Ctx other : list) {
                if (other == candidate) continue;
                Relation relation = compare(other, candidate);
                if (relation == Relation.STRICTER
                        || (relation == Relation.EQUAL && id(other) < id(candidate))) {
                    dominated = true;
                    break;
                }
            }
            if (!dominated) out.add(candidate);
        }
        if (out.isEmpty() && !list.isEmpty()) out.add(list.get(0));
        return out;
    }

    private Relation relationToWinner(Ctx candidate, List<Ctx> winners) {
        boolean stricter = false;
        boolean equal = false;
        boolean looser = false;
        for (Ctx winner : winners) {
            if (Objects.equals(candidate.rule().getId(), winner.rule().getId())) {
                equal = true;
                continue;
            }
            Relation relation = compare(candidate, winner);
            if (relation == Relation.STRICTER) stricter = true;
            else if (relation == Relation.EQUAL) equal = true;
            else if (relation == Relation.LOOSER) looser = true;
        }
        if (stricter) return Relation.STRICTER;
        if (equal) return Relation.EQUAL;
        if (looser) return Relation.LOOSER;
        return Relation.INCOMPARABLE;
    }

    /** 多个不可比较的 winner 并存时，为每个 loser 选择关系最贴近的分支作为并入目标。 */
    private Ctx bestWinnerFor(Ctx loser, List<Ctx> winners) {
        Ctx best = winners.get(0);
        int bestScore = Integer.MIN_VALUE;
        for (Ctx winner : winners) {
            int score = switch (compare(loser, winner)) {
                case STRICTER -> 4;
                case EQUAL -> 3;
                case LOOSER -> 2;
                case INCOMPARABLE -> 1;
            };
            if (score > bestScore) {
                bestScore = score;
                best = winner;
            }
        }
        return best;
    }

    private Relation relationToBaselines(Ctx company, List<Ctx> baselines) {
        if (baselines.isEmpty()) return Relation.EQUAL;
        boolean stricter = false;
        boolean equal = false;
        boolean looser = false;
        for (Ctx baseline : baselines) {
            Relation relation = compare(company, baseline);
            if (relation == Relation.STRICTER) stricter = true;
            else if (relation == Relation.EQUAL) equal = true;
            else if (relation == Relation.LOOSER) looser = true;
        }
        if (looser) return Relation.LOOSER;
        if (stricter) return Relation.STRICTER;
        if (equal) return Relation.EQUAL;
        return Relation.INCOMPARABLE;
    }

    private Relation compare(Ctx left, Ctx right) {
        return RuleStrictness.compare(left.rule().getDsl(), left.rule().getReviewRequired(),
                right.rule().getDsl(), right.rule().getReviewRequired(), contentEquivalence);
    }

    /** 合并预览/应用前，把所有同义务家族、可能仅材料名或 content 不同的规则对批量预取一次等价结论。 */
    private void prefetchEquivalence(List<Ctx> contexts) {
        if (contentEquivalence == null || contexts == null || contexts.size() < 2) return;
        Map<String, List<Ctx>> byFamily = contexts.stream().collect(Collectors.groupingBy(
                Ctx::planKey, LinkedHashMap::new, Collectors.toList()));
        List<ContentEquivalence.Query> queries = new ArrayList<>();
        List<ContentEquivalence.MaterialQuery> materialQueries = new ArrayList<>();
        for (List<Ctx> group : byFamily.values()) {
            for (int i = 0; i < group.size(); i++) {
                for (int j = i + 1; j < group.size(); j++) {
                    String leftDsl = group.get(i).rule().getDsl();
                    String rightDsl = group.get(j).rule().getDsl();
                    queries.addAll(ContentEquivalence.between(leftDsl, rightDsl));
                    materialQueries.addAll(ContentEquivalence.betweenMaterials(leftDsl, rightDsl));
                }
            }
        }
        if (!queries.isEmpty()) contentEquivalence.prefetch(queries);
        if (!materialQueries.isEmpty()) contentEquivalence.prefetchMaterials(materialQueries);
    }

    /**
     * 同一义务家族内把语义等价的材料名归为同一等价类，并用代表名作为条件维度，
     * 避免「书面租赁合同」与「租赁合同」这类措辞差异把同一分支拆开；
     * 等价判定只服务合并分组，不改规则 DSL 与命中执行。
     */
    private List<Ctx> canonicalizeMaterials(List<Ctx> contexts) {
        if (contentEquivalence == null || contexts == null || contexts.isEmpty()) return contexts;
        Map<String, List<Ctx>> byFamily = contexts.stream().collect(Collectors.groupingBy(
                Ctx::planKey, LinkedHashMap::new, Collectors.toList()));
        Map<String, Map<String, String>> canonicalByFamily = new LinkedHashMap<>();
        for (Map.Entry<String, List<Ctx>> entry : byFamily.entrySet()) {
            Set<String> names = new TreeSet<>();
            for (Ctx c : entry.getValue()) {
                names.addAll(ContentEquivalence.materialNames(c.rule().getDsl()));
            }
            canonicalByFamily.put(entry.getKey(), canonicalMaterials(names));
        }
        List<Ctx> out = new ArrayList<>(contexts.size());
        for (Ctx c : contexts) {
            Map<String, String> canonical = canonicalByFamily.getOrDefault(c.planKey(), Map.of());
            String dimension = canonical.isEmpty() ? c.dimension()
                    : RuleMergeKey.conditionDimension(c.rule().getDsl(),
                    name -> canonical.getOrDefault(name, name));
            if (dimension.equals(c.dimension())) {
                out.add(c);
            } else {
                out.add(new Ctx(c.rule(), c.clause(), c.policy(), c.ownerKey(), c.tier(),
                        c.familyKey(), c.planKey(), dimension, c.conditionKey(), c.sources()));
            }
        }
        return out;
    }

    /** 按字典序确定性地把等价材料名聚成类，类内最小名为代表名。 */
    private Map<String, String> canonicalMaterials(Set<String> names) {
        List<String> sorted = names.stream()
                .filter(n -> n != null && !n.isBlank())
                .distinct().sorted().toList();
        Map<String, String> out = new LinkedHashMap<>();
        List<String> reps = new ArrayList<>();
        for (String name : sorted) {
            String match = null;
            for (String rep : reps) {
                if (contentEquivalence.materialEquivalent(name, rep)) {
                    match = rep;
                    break;
                }
            }
            if (match == null) {
                reps.add(name);
                match = name;
            }
            out.put(name, match);
        }
        return out;
    }

    private Map<String, Object> brief(Ctx c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.rule().getId());
        m.put("code", c.rule().getCode());
        m.put("name", c.rule().getName());
        m.put("reviewRequired", c.rule().getReviewRequired());
        m.put("dsl", c.rule().getDsl());
        m.put("clauseRef", c.rule().getClauseRef());
        m.put("tier", c.tier());
        m.put("ownerCompanyKey", c.ownerKey());
        m.put("dimension", c.dimension());
        m.put("effective", c.rule().getEffective());
        m.put("mergedInto", c.rule().getMergedInto());
        m.put("sources", c.sources().stream().map(s -> {
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("id", s.getId());
            source.put("policyId", s.getPolicyId());
            source.put("policyTitle", s.getPolicyTitle());
            source.put("clauseNo", s.getClauseNo());
            source.put("sourceRole", s.getSourceRole());
            source.put("relation", s.getRelation());
            return source;
        }).toList());
        // 规则涉及的政策集合：来源为空时回落到条款所属政策，供前端判断是否已纳入基线。
        List<Long> policyIds = c.sources().stream()
                .map(RuleSource::getPolicyId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (policyIds.isEmpty() && c.clause() != null && c.clause().getPolicyId() != null) {
            policyIds = List.of(c.clause().getPolicyId());
        }
        m.put("policyIds", policyIds);
        m.put("policyId", policyIds.isEmpty() ? null : policyIds.get(0));
        return m;
    }

    private Map<String, Object> summary(List<Ctx> contexts, List<Map<String, Object>> plans) {
        Set<String> families = new TreeSet<>();
        for (Ctx c : contexts) families.add(c.planKey());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rules", contexts.size());
        out.put("families", families.size());
        out.put("plans", plans);
        return out;
    }

    private static long id(Ctx c) {
        return c.rule().getId() == null ? Long.MAX_VALUE : c.rule().getId();
    }

    private static String stageOf(String familyKey) {
        String[] parts = familyKey == null ? new String[0] : familyKey.split("\\|", -1);
        return parts.length > 1 ? parts[1] : "";
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) return first;
        if (second != null && !second.isBlank()) return second;
        return null;
    }

    private record Ctx(Rule rule, Clause clause, Policy policy, String ownerKey, String tier,
                       String familyKey, String planKey, String dimension, String conditionKey,
                       List<RuleSource> sources) {
    }
}
