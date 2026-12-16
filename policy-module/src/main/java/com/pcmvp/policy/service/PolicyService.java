package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.audit.PolicyAudit;
import com.pcmvp.policy.classify.LeaseSegmentDetector;
import com.pcmvp.policy.classify.PolicyScenarioDetector;
import com.pcmvp.policy.dedup.DedupCheck;
import com.pcmvp.policy.dedup.PolicyDedupService;
import com.pcmvp.policy.dedup.PolicyDuplicateException;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.Obligation;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyCategory;
import com.pcmvp.policy.domain.PolicyLibrary;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.ObligationMapper;
import com.pcmvp.policy.mapper.PolicyCategoryMapper;
import com.pcmvp.policy.mapper.PolicyLibraryMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.owner.CompanyNameParser;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleCategory;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.model.GroupCode;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.SegmentException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 政策管理（M1：上传/列表/详情+条款浏览）。
 * M2 接入拆解流水线：上传后触发 agent-module 五步拆解（状态 draft→decomposing→decomposed）。
 */
@Service
public class PolicyService {

    private static final Logger log = LoggerFactory.getLogger(PolicyService.class);

    private final PolicyMapper policyMapper;
    private final ClauseMapper clauseMapper;
    private final ObligationMapper obligationMapper;
    private final com.pcmvp.rule.mapper.RuleMapper ruleMapper;
    private final RuleSourceMapper ruleSourceMapper;
    private final RuleSetMapper ruleSetMapper;
    private final RuleCategoryMapper ruleCategoryMapper;
    private final PolicyCategoryMapper categoryMapper;
    private final PolicyLibraryMapper libraryMapper;
    private final PolicyDocService docService;
    private final PolicyDedupService dedupService;
    private final PolicyScenarioDetector scenarioDetector;
    private final LeaseSegmentDetector segmentDetector;
    private final ObjectProvider<PolicyAudit> auditProvider;

    public PolicyService(PolicyMapper policyMapper, ClauseMapper clauseMapper,
                         ObligationMapper obligationMapper, com.pcmvp.rule.mapper.RuleMapper ruleMapper,
                         RuleSourceMapper ruleSourceMapper,
                         RuleSetMapper ruleSetMapper, RuleCategoryMapper ruleCategoryMapper,
                         PolicyCategoryMapper categoryMapper, PolicyLibraryMapper libraryMapper,
                         PolicyDocService docService, PolicyDedupService dedupService,
                         PolicyScenarioDetector scenarioDetector, LeaseSegmentDetector segmentDetector,
                         ObjectProvider<PolicyAudit> auditProvider) {
        this.policyMapper = policyMapper;
        this.clauseMapper = clauseMapper;
        this.obligationMapper = obligationMapper;
        this.ruleMapper = ruleMapper;
        this.ruleSourceMapper = ruleSourceMapper;
        this.ruleSetMapper = ruleSetMapper;
        this.ruleCategoryMapper = ruleCategoryMapper;
        this.categoryMapper = categoryMapper;
        this.libraryMapper = libraryMapper;
        this.docService = docService;
        this.dedupService = dedupService;
        this.scenarioDetector = scenarioDetector;
        this.segmentDetector = segmentDetector;
        this.auditProvider = auditProvider;
    }

    public List<Map<String, Object>> tree() {
        List<Policy> policies = policyMapper.selectList(null);
        List<Map<String, Object>> out = new ArrayList<>();
        for (PolicyCategory category : categoryMapper.selectList(
                new LambdaQueryWrapper<PolicyCategory>().orderByAsc(PolicyCategory::getId))) {
            List<Map<String, Object>> libs = new ArrayList<>();
            for (PolicyLibrary lib : libraryMapper.selectList(new LambdaQueryWrapper<PolicyLibrary>()
                    .eq(PolicyLibrary::getCategoryId, category.getId())
                    .orderByAsc(PolicyLibrary::getId))) {
                long count = policies.stream().filter(p -> lib.getId().equals(p.getLibraryId())).count();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", lib.getId());
                row.put("name", lib.getName());
                row.put("description", lib.getDescription());
                row.put("groupCode", lib.getGroupCode());
                row.put("leaseSegment", lib.getLeaseSegment());
                row.put("policyCount", count);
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

    @Transactional
    public PolicyCategory createCategory(String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类名称必填");
        }
        PolicyCategory category = new PolicyCategory();
        category.setName(name.trim());
        category.setCreatedAt(LocalDateTime.now());
        categoryMapper.insert(category);
        return category;
    }

    @Transactional
    public PolicyLibrary createLibrary(Long categoryId, String name, String description,
                                       String groupCode, String leaseSegment) {
        if (categoryMapper.selectById(categoryId) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类不存在");
        }
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "子库名称必填");
        }
        GroupCode group = GroupCode.parse(groupCode);
        if (group == null) {
            group = GroupCode.OTHER;
        }
        LeaseSegment segment = LeaseSegment.parse(leaseSegment);
        if (group.isLease() && segment == null) {
            throw SegmentException.required("租赁子库必须选择租赁条线（政府物业 / 集体物业）");
        }
        if (!group.isLease() && segment != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非租赁分组不能设置租赁条线");
        }
        PolicyLibrary lib = new PolicyLibrary();
        lib.setCategoryId(categoryId);
        lib.setName(name.trim());
        lib.setDescription(description);
        lib.setScenario(group.scenario());
        lib.setGroupCode(group.name());
        lib.setLeaseSegment(segment == null ? null : segment.name());
        lib.setCreatedAt(LocalDateTime.now());
        libraryMapper.insert(lib);
        if (group.isLease()) {
            ensureRuleSet(lib);
        }
        return lib;
    }

    /** 建租赁子库时同步建同名、同分组、同条线的规则集，避免子库建了但规则无处可放。 */
    private void ensureRuleSet(PolicyLibrary lib) {
        PolicyCategory category = categoryMapper.selectById(lib.getCategoryId());
        RuleCategory ruleCategory = null;
        if (category != null && category.getName() != null) {
            ruleCategory = ruleCategoryMapper.selectOne(new LambdaQueryWrapper<RuleCategory>()
                    .eq(RuleCategory::getName, category.getName())
                    .orderByAsc(RuleCategory::getId)
                    .last("LIMIT 1"));
        }
        if (ruleCategory == null) {
            log.warn("skip auto rule set: no rule category for library {} categoryId={}", lib.getName(), lib.getCategoryId());
            return;
        }
        Long exists = ruleSetMapper.selectCount(new LambdaQueryWrapper<RuleSet>()
                .eq(RuleSet::getCategoryId, ruleCategory.getId())
                .eq(RuleSet::getName, lib.getName())
                .eq(RuleSet::getGroupCode, lib.getGroupCode())
                .eq(RuleSet::getLeaseSegment, lib.getLeaseSegment()));
        if (exists != null && exists > 0) {
            return;
        }
        RuleSet set = new RuleSet();
        set.setCategoryId(ruleCategory.getId());
        set.setName(lib.getName());
        set.setDescription(lib.getDescription());
        set.setScenario(lib.getScenario());
        set.setGroupCode(lib.getGroupCode());
        set.setLeaseSegment(lib.getLeaseSegment());
        set.setCreatedAt(LocalDateTime.now());
        ruleSetMapper.insert(set);
    }

    public List<Policy> list(Long libraryId, String validity) {
        LambdaQueryWrapper<Policy> q = new LambdaQueryWrapper<Policy>().orderByDesc(Policy::getId);
        if (libraryId != null) q.eq(Policy::getLibraryId, libraryId);
        List<Policy> rows = policyMapper.selectList(q);
        rows.forEach(this::markValidity);
        if ("effective".equals(validity) || "expired".equals(validity)) {
            return rows.stream().filter(p -> validity.equals(p.getValidity())).toList();
        }
        return rows;
    }

    private void markValidity(Policy p) {
        boolean expired = p.getExpireDate() != null && p.getExpireDate().isBefore(LocalDate.now());
        p.setValidity(expired ? "expired" : "effective");
    }

    public Policy get(Long id) {
        Policy p = policyMapper.selectById(id);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        markValidity(p);
        return p;
    }

    @Transactional
    public Policy create(Policy p) {
        DedupCheck check = dedupService.check(p.getSourceText(), p.getDocNo(), p.getLibraryId(), null);
        if (check.blocked()) {
            // 拦截本身由 409 响应与请求日志留痕；这里不再写审计链：
            // 抛异常会回滚当前事务，写进去的审计行也会一起消失
            throw PolicyDuplicateException.exact(check);
        }
        String reason = p.getDedupReason() == null ? null : p.getDedupReason().trim();
        if (check.needsAck() && (reason == null || reason.isEmpty())) {
            throw PolicyDuplicateException.needsAck(check);
        }
        // 粘贴入库不提供条线覆盖：内容与所选子线条线强冲突时直接要求换子库，避免绕过
        PolicyLibrary library = p.getLibraryId() == null ? null : libraryMapper.selectById(p.getLibraryId());
        LeaseSegmentDetector.Check segmentCheck = segmentDetector.check(
                library == null ? null : library.getLeaseSegment(), p.getTitle(), p.getSourceText(), null);
        if ("block".equals(segmentCheck.conflict())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "内容更像" + LeaseSegmentDetector.label(segmentCheck.detected()) + "，请切换子库后再入库");
        }
        Policy saved = insertDraft(p);
        docService.rebuild(saved.getId());
        classify(saved);
        if (check.needsAck()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reason", reason);
            payload.put("candidates", check.candidateIds().toString());
            payload.put("sourceType", p.getSourceType() == null ? "paste" : p.getSourceType());
            payload.put("title", saved.getTitle());
            audit("DEDUP_OVERRIDE", saved.getId(), payload);
        }
        return get(saved.getId());
    }

    /**
     * 只插入政策并置 draft，不重建分片。
     * <p>摄取确认必须走这条：先拿 policyId 回填 policy_source_file.policy_id，
     * 再统一 rebuild 一次，否则 rebuild 里的锚点服务按 policyId 查不到来源文件，页码会全丢。
     */
    @Transactional
    public Policy insertDraft(Policy p) {
        p.setId(null);
        p.setStatus("draft");
        p.setVersion(p.getVersion() == null ? "v1" : p.getVersion());
        // 正文指纹只在这里算一次：粘贴创建与文件确认入库都会经过
        dedupService.fillFingerprint(p);
        // 企业制度归属解析：从标题提取归属企业与核心字号；公共政策（解析不出）留空待人工补填
        if (p.getOwnerCompany() == null && p.getOwnerCompanyKey() == null) {
            CompanyNameParser.Result owner = CompanyNameParser.parseInstitution(p.getTitle());
            if (owner != null) {
                p.setOwnerCompany(owner.ownerCompany());
                p.setOwnerCompanyKey(owner.coreKey());
            }
        }
        if (p.getLibraryId() == null) {
            PolicyLibrary fallback = libraryMapper.selectOne(new LambdaQueryWrapper<PolicyLibrary>()
                    .eq(PolicyLibrary::getName, "未归类").last("LIMIT 1"));
            if (fallback != null) p.setLibraryId(fallback.getId());
        }
        PolicyLibrary library = p.getLibraryId() == null ? null : libraryMapper.selectById(p.getLibraryId());
        if (library != null) {
            boolean leaseLibrary = GroupCode.LEASE.name().equals(library.getGroupCode());
            if (leaseLibrary && (library.getLeaseSegment() == null || library.getLeaseSegment().isBlank())) {
                throw SegmentException.required("租赁子库缺少租赁条线，政策无法入库");
            }
            // 条线以子库为准：政策不允许自带与子库不一致的条线
            p.setLeaseSegment(library.getLeaseSegment());
        }
        policyMapper.insert(p);
        return p;
    }

    /** 摄取确认后重建分片；包一层是为了让调用方不必依赖 PolicyDocService */
    @Transactional
    public void rebuildChunks(Long policyId) {
        docService.rebuild(policyId);
    }

    /** 粘贴入库/重建后补一次业务域分类；纯解析，不触发 LLM。 */
    private void classify(Policy policy) {
        if (policy == null || policy.getId() == null) return;
        List<Clause> clauses = clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                .eq(Clause::getPolicyId, policy.getId())
                .eq(Clause::getStatus, "active")
                .orderByAsc(Clause::getId));
        if (clauses.isEmpty()) return;
        PolicyScenarioDetector.Detection detection =
                scenarioDetector.detect(policy.getTitle(), PolicyScenarioDetector.fromClauses(clauses));
        policyMapper.update(null, new LambdaUpdateWrapper<Policy>()
                .eq(Policy::getId, policy.getId())
                .set(Policy::getClassification, detection.policyType()));
        policy.setClassification(detection.policyType());
    }

    @Transactional
    public Policy update(Long id, Policy in) {
        Policy existing = get(id);
        boolean libraryChanged = in.getLibraryId() != null
                && !Objects.equals(in.getLibraryId(), existing.getLibraryId());
        RuleSet targetSet = null;
        String scenario = null;
        String segment = null;
        if (libraryChanged) {
            PolicyLibrary target = requireLibrary(in.getLibraryId());
            targetSet = resolveRuleSet(target);
            scenario = scenarioOf(target, targetSet);
            segment = target.getLeaseSegment();
        }
        policyMapper.update(null, new LambdaUpdateWrapper<Policy>()
                .eq(Policy::getId, id)
                .set(Policy::getExpireDate, in.getExpireDate())
                // 归属企业允许人工编辑修正，请求体透传这两列
                .set(in.getOwnerCompany() != null, Policy::getOwnerCompany, in.getOwnerCompany())
                .set(in.getOwnerCompanyKey() != null, Policy::getOwnerCompanyKey, in.getOwnerCompanyKey())
                .set(in.getLibraryId() != null, Policy::getLibraryId, in.getLibraryId())
                .set(libraryChanged, Policy::getLeaseSegment, segment));
        if (libraryChanged && !"composite".equals(existing.getClassification())) {
            syncRelatedRules(id, targetSet, scenario, segment);
        }
        return get(id);
    }

    /**
     * 切换政策类别（所属子库），并把由该政策拆解出的规则同步到目标类别对应的规则集。
     * <p>原文、条款、分片和问答不重建：它们只依赖政策本体，不依赖类别。
     * 规则按「同分类名 + 同子库名 → 同子库名 → 场景 → 未归集」顺序寻找目标规则集，
     * 找不到时回落到「未归集」，避免规则继续留在原类别的规则集里。
     * <p>条线随子库走：政策与规则一起改，避免政策在政府子库而规则还挂在集体条线。
     */
    @Transactional
    public Map<String, Object> changeLibrary(Long id, Long libraryId) {
        if (libraryId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "目标类别必填");
        }
        Policy p = get(id);
        if (Objects.equals(libraryId, p.getLibraryId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "政策已经在目标类别中");
        }
        PolicyLibrary target = requireLibrary(libraryId);
        PolicyCategory targetCategory = categoryMapper.selectById(target.getCategoryId());
        RuleSet targetSet = resolveRuleSet(target);
        String scenario = scenarioOf(target, targetSet);
        String fromSegment = p.getLeaseSegment();
        String toSegment = target.getLeaseSegment();
        Long fromLibraryId = p.getLibraryId();

        policyMapper.update(null, new LambdaUpdateWrapper<Policy>()
                .eq(Policy::getId, id)
                .set(Policy::getLibraryId, libraryId)
                .set(Policy::getLeaseSegment, toSegment)
                .set(Policy::getUpdatedAt, LocalDateTime.now()));
        int movedRules = "composite".equals(p.getClassification())
                ? 0 : syncRelatedRules(id, targetSet, scenario, toSegment);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fromLibraryId", fromLibraryId);
        payload.put("toLibraryId", libraryId);
        payload.put("toLibraryName", target.getName());
        payload.put("toRuleSetId", targetSet == null ? null : targetSet.getId());
        payload.put("toRuleSetName", targetSet == null ? null : targetSet.getName());
        payload.put("fromSegment", fromSegment);
        payload.put("toSegment", toSegment);
        payload.put("movedRules", movedRules);
        audit("POLICY_LIBRARY_CHANGE", id, payload);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policy", get(id));
        out.put("fromLibraryId", fromLibraryId);
        out.put("libraryId", libraryId);
        out.put("libraryName", target.getName());
        out.put("categoryId", target.getCategoryId());
        out.put("categoryName", targetCategory == null ? null : targetCategory.getName());
        out.put("ruleSetId", targetSet == null ? null : targetSet.getId());
        out.put("ruleSetName", targetSet == null ? null : targetSet.getName());
        out.put("scenario", scenario);
        out.put("fromSegment", fromSegment);
        out.put("toSegment", toSegment);
        out.put("movedRules", movedRules);
        return out;
    }

    private PolicyLibrary requireLibrary(Long libraryId) {
        PolicyLibrary target = libraryMapper.selectById(libraryId);
        if (target == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "目标类别不存在");
        }
        return target;
    }

    /**
     * 解析目标子库对应的规则集：同名优先，且必须同分组同条线。
     * 租赁子库只认同条线规则集，找不到直接拒绝——不允许把政府政策挂到集体规则集，也不允许回落未归集。
     */
    private RuleSet resolveRuleSet(PolicyLibrary library) {
        GroupCode group = GroupCode.parse(library.getGroupCode());
        String segment = library.getLeaseSegment();
        PolicyCategory policyCategory = categoryMapper.selectById(library.getCategoryId());
        if (policyCategory != null && policyCategory.getName() != null) {
            RuleCategory ruleCategory = ruleCategoryMapper.selectOne(new LambdaQueryWrapper<RuleCategory>()
                    .eq(RuleCategory::getName, policyCategory.getName())
                    .orderByAsc(RuleCategory::getId)
                    .last("LIMIT 1"));
            if (ruleCategory != null) {
                RuleSet byName = ruleSetMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                        .eq(RuleSet::getCategoryId, ruleCategory.getId())
                        .eq(RuleSet::getName, library.getName())
                        .eq(group != null, RuleSet::getGroupCode, group == null ? null : group.name())
                        .eq(segment != null, RuleSet::getLeaseSegment, segment)
                        .orderByAsc(RuleSet::getId)
                        .last("LIMIT 1"));
                if (byName != null) {
                    return byName;
                }
            }
        }
        RuleSet byName = ruleSetMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                .eq(RuleSet::getName, library.getName())
                .eq(group != null, RuleSet::getGroupCode, group == null ? null : group.name())
                .eq(segment != null, RuleSet::getLeaseSegment, segment)
                .orderByAsc(RuleSet::getId)
                .last("LIMIT 1"));
        if (byName != null) {
            return byName;
        }
        if (group != null && group.isLease()) {
            throw SegmentException.required("缺少「" + library.getName() + "」规则集，政策拆出的规则无处归集，请先创建");
        }
        if (group != null && group.scenario() != null) {
            RuleSet byScenario = ruleSetMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                    .eq(RuleSet::getScenario, group.scenario())
                    .orderByAsc(RuleSet::getId)
                    .last("LIMIT 1"));
            if (byScenario != null) {
                return byScenario;
            }
        }
        return ruleSetMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                .eq(RuleSet::getName, "未归集")
                .orderByAsc(RuleSet::getId)
                .last("LIMIT 1"));
    }

    private static String scenarioOf(PolicyLibrary library, RuleSet set) {
        if (set != null && set.getScenario() != null && !set.getScenario().isBlank()) {
            return set.getScenario();
        }
        return scenarioOfLibraryName(library.getName());
    }

    /** 标准三资子库名称 → 审核场景；自定义子库没有预设场景时返回 null。 */
    static String scenarioOfLibraryName(String name) {
        if (name == null) {
            return null;
        }
        String normalized = name.replaceAll("\\s+", "");
        if (normalized.contains("担保")) {
            return "guarantee";
        }
        if (normalized.contains("租赁")) {
            return "lease";
        }
        if (normalized.contains("处置")) {
            return "asset";
        }
        return null;
    }

    /**
     * 把政策拆解出的规则迁到目标规则集，并同步规则场景与条线。
     * <p>判定归属用条款关联和 D-{policyId}- 编号，与详情页「规则」Tab 的口径一致。
     */
    private int syncRelatedRules(Long policyId, RuleSet targetSet, String scenario, String segment) {
        List<Long> clauseIds = clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                        .eq(Clause::getPolicyId, policyId))
                .stream().map(Clause::getId).toList();
        List<Rule> related = ruleMapper.selectList(new LambdaQueryWrapper<Rule>()
                .and(w -> {
                    w.likeRight(Rule::getCode, "D-" + policyId + "-");
                    if (!clauseIds.isEmpty()) {
                        w.or().in(Rule::getClauseId, clauseIds);
                    }
                }));
        Long setId = targetSet == null ? null : targetSet.getId();
        for (Rule rule : related) {
            rule.setSetId(setId);
            rule.setScenario(scenario);
            rule.setLeaseSegment(segment);
            rule.touch();
            ruleMapper.updateById(rule);
        }
        return related.size();
    }

    /** 本政策拆出的规则，加上已并入其他政策规则的本政策纳入依据（仅已发布生效规则）。 */
    public List<com.pcmvp.rule.domain.Rule> rulesOf(Long id) {
        Policy p = get(id);
        List<Long> clauseIds = clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                        .eq(Clause::getPolicyId, id)
                        .eq(Clause::getStatus, "active"))
                .stream().map(Clause::getId).toList();
        String refKey = null;
        if (p.getTitle() != null && p.getTitle().contains("（演示版）")) {
            if (p.getTitle().contains("担保")) refKey = "担保";
            else if (p.getTitle().contains("租赁")) refKey = "租赁";
            else if (p.getTitle().contains("处置")) refKey = "演示办法";
        }
        List<Long> includedRuleIds = includedPublishedRuleIds(id);
        LambdaQueryWrapper<com.pcmvp.rule.domain.Rule> q = new LambdaQueryWrapper<>();
        String codePrefix = "D-" + id + "-";
        String key = refKey;
        q.and(w -> {
            w.likeRight(com.pcmvp.rule.domain.Rule::getCode, codePrefix);
            if (!clauseIds.isEmpty()) w.or().in(com.pcmvp.rule.domain.Rule::getClauseId, clauseIds);
            if (key != null) w.or().like(com.pcmvp.rule.domain.Rule::getClauseRef, key);
            if (!includedRuleIds.isEmpty()) w.or().in(com.pcmvp.rule.domain.Rule::getId, includedRuleIds);
        });
        q.orderByAsc(com.pcmvp.rule.domain.Rule::getCode);
        List<com.pcmvp.rule.domain.Rule> list = ruleMapper.selectList(q);
        attachSources(list);
        return list;
    }

    /** 通过 rule_source 纳入本政策条款的已发布生效规则（合并发布后原草稿可能已被清理，出处仍保留）。 */
    private List<Long> includedPublishedRuleIds(Long policyId) {
        List<Long> sourceRuleIds = ruleSourceMapper.selectList(new LambdaQueryWrapper<RuleSource>()
                        .eq(RuleSource::getPolicyId, policyId))
                .stream().map(RuleSource::getRuleId).filter(Objects::nonNull).distinct().toList();
        if (sourceRuleIds.isEmpty()) return List.of();
        return ruleMapper.selectList(new LambdaQueryWrapper<com.pcmvp.rule.domain.Rule>()
                        .in(com.pcmvp.rule.domain.Rule::getId, sourceRuleIds)
                        .eq(com.pcmvp.rule.domain.Rule::getStatus, "published")
                        .eq(com.pcmvp.rule.domain.Rule::getEnabled, true)
                        .isNull(com.pcmvp.rule.domain.Rule::getMergedInto)
                        .and(w -> w.isNull(com.pcmvp.rule.domain.Rule::getEffective)
                                .or().eq(com.pcmvp.rule.domain.Rule::getEffective, true)))
                .stream().map(com.pcmvp.rule.domain.Rule::getId).toList();
    }

    private void attachSources(List<com.pcmvp.rule.domain.Rule> list) {
        if (list.isEmpty()) return;
        List<Long> ids = list.stream().map(com.pcmvp.rule.domain.Rule::getId).toList();
        List<RuleSource> all = ruleSourceMapper.selectList(new LambdaQueryWrapper<RuleSource>()
                .in(RuleSource::getRuleId, ids)
                .orderByAsc(RuleSource::getId));
        Map<Long, List<RuleSource>> byRule = new LinkedHashMap<>();
        for (RuleSource source : all) {
            byRule.computeIfAbsent(source.getRuleId(), k -> new ArrayList<>()).add(source);
        }
        for (com.pcmvp.rule.domain.Rule rule : list) {
            rule.setSources(byRule.getOrDefault(rule.getId(), List.of()));
        }
    }

    /** 人工修正义务（AI产出可改，标记revised_by=human，体现"AI提效、人定性"） */
    @Transactional
    public com.pcmvp.policy.domain.Obligation reviseObligation(Long id, com.pcmvp.policy.domain.Obligation in) {
        com.pcmvp.policy.domain.Obligation o = obligationMapper.selectById(id);
        if (o == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "义务不存在");
        if (in.getDescription() != null) o.setDescription(in.getDescription());
        if (in.getDept() != null) o.setDept(in.getDept());
        if (in.getThreshold() != null) o.setThreshold(in.getThreshold());
        if (in.getDeadline() != null) o.setDeadline(in.getDeadline());
        o.setRevisedBy("human");
        obligationMapper.updateById(o);
        return o;
    }

    /** 政策详情（含条款与义务，五级视图的 M1 简化版：政策→条款→义务） */
    public Map<String, Object> detail(Long id) {
        Policy p = get(id);
        // 软失效条款（重建后原文已不存在）不展示，但其 ID 仍保留供历史规则/审计追溯
        List<Clause> clauses = clauseMapper.selectList(
                new LambdaQueryWrapper<Clause>()
                        .eq(Clause::getPolicyId, id)
                        .eq(Clause::getStatus, "active")
                        .orderByAsc(Clause::getId));
        List<Map<String, Object>> clauseViews = clauses.stream().map(c -> {
            Map<String, Object> cv = new LinkedHashMap<>();
            cv.put("clause", c);
            cv.put("obligations", obligationMapper.selectList(
                    new LambdaQueryWrapper<Obligation>().eq(Obligation::getClauseId, c.getId())));
            return cv;
        }).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policy", p);
        out.put("clauses", clauseViews);
        out.put("ruleDrafts", ruleMapper.selectList(
                new LambdaQueryWrapper<com.pcmvp.rule.domain.Rule>()
                        .eq(com.pcmvp.rule.domain.Rule::getClauseId,
                                clauses.isEmpty() ? -1L : clauses.get(0).getId())
                        .or().like(com.pcmvp.rule.domain.Rule::getCode, "D-" + id + "-")
                        .orderByAsc(com.pcmvp.rule.domain.Rule::getCode)));
        return out;
    }

    /** 政策级审计只做 best-effort：审计写入失败不能影响政策入库本身。 */
    private void audit(String action, Long policyId, Map<String, Object> payload) {
        if (policyId == null) {
            return;
        }
        PolicyAudit sink = auditProvider.getIfAvailable();
        if (sink == null) {
            return;
        }
        try {
            sink.record(action, policyId, payload);
        } catch (RuntimeException e) {
            log.warn("policy audit failed action={} policyId={} reason={}", action, policyId, e.getMessage());
        }
    }
}
