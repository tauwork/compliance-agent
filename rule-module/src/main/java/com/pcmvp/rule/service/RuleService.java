package com.pcmvp.rule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleCategory;
import com.pcmvp.rule.domain.RuleSet;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.ClauseItemExcerptMapper;
import com.pcmvp.rule.mapper.RuleCategoryMapper;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSetMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.model.ClauseItemExcerpt;
import com.pcmvp.rule.model.GroupCode;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.SegmentException;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 规则管理：CRUD、启停热更新、草稿状态流转（draft→trial→published/rejected） */
@Service
public class RuleService {

    private static final Logger log = LoggerFactory.getLogger(RuleService.class);

    private final RuleMapper mapper;
    private final RuleCategoryMapper categoryMapper;
    private final RuleSetMapper setMapper;
    private final RuleSourceMapper sourceMapper;
    private final ClauseItemExcerptMapper clauseItemExcerpts;
    private final DroolsEvalService evalService;
    @Autowired(required = false)
    private RuleTierResolver tierResolver;

    public RuleService(RuleMapper mapper, RuleCategoryMapper categoryMapper, RuleSetMapper setMapper,
                       RuleSourceMapper sourceMapper, ClauseItemExcerptMapper clauseItemExcerpts,
                       DroolsEvalService evalService) {
        this.mapper = mapper;
        this.categoryMapper = categoryMapper;
        this.setMapper = setMapper;
        this.sourceMapper = sourceMapper;
        this.clauseItemExcerpts = clauseItemExcerpts;
        this.evalService = evalService;
    }

    /** 测试/非 Spring 场景可显式注入层级解析器；生产由 Spring 注入。 */
    void setTierResolver(RuleTierResolver tierResolver) {
        this.tierResolver = tierResolver;
    }

    public List<Map<String, Object>> tree() {
        List<Rule> rules = mapper.selectList(null);
        List<Map<String, Object>> out = new ArrayList<>();
        for (RuleCategory category : categoryMapper.selectList(
                new LambdaQueryWrapper<RuleCategory>().orderByAsc(RuleCategory::getId))) {
            List<Map<String, Object>> sets = new ArrayList<>();
            for (RuleSet set : setMapper.selectList(new LambdaQueryWrapper<RuleSet>()
                    .eq(RuleSet::getCategoryId, category.getId())
                    .orderByAsc(RuleSet::getId))) {
                // 正式口径：已被并入其他规则的条目不重复计数
                long count = rules.stream()
                        .filter(r -> set.getId().equals(r.getSetId()))
                        .filter(r -> !"merged".equals(r.getStatus()) && r.getMergedInto() == null)
                        .count();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", set.getId());
                row.put("name", set.getName());
                row.put("description", set.getDescription());
                row.put("scenario", set.getScenario());
                row.put("groupCode", set.getGroupCode());
                row.put("leaseSegment", set.getLeaseSegment());
                row.put("ruleCount", count);
                sets.add(row);
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", category.getId());
            node.put("name", category.getName());
            node.put("sets", sets);
            out.add(node);
        }
        return out;
    }

    @Transactional
    public RuleCategory createCategory(String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类名称必填");
        }
        RuleCategory category = new RuleCategory();
        category.setName(name.trim());
        category.setCreatedAt(LocalDateTime.now());
        categoryMapper.insert(category);
        return category;
    }

    @Transactional
    public RuleCategory renameCategory(Long id, String name) {
        RuleCategory category = categoryMapper.selectById(id);
        if (category == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分类不存在");
        }
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类名称必填");
        }
        category.setName(name.trim());
        categoryMapper.updateById(category);
        return category;
    }

    /** 删除分类及其规则集。规则保留，改放到其他分类下的「未归集」；没有则暂时不归属。 */
    @Transactional
    public void deleteCategory(Long id) {
        if (categoryMapper.selectById(id) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "分类不存在");
        }
        List<Long> setIds = setMapper.selectList(new LambdaQueryWrapper<RuleSet>()
                        .eq(RuleSet::getCategoryId, id))
                .stream().map(RuleSet::getId).toList();
        if (!setIds.isEmpty()) {
            RuleSet fallback = setMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                    .eq(RuleSet::getName, "未归集")
                    .notIn(RuleSet::getId, setIds)
                    .orderByAsc(RuleSet::getId)
                    .last("LIMIT 1"));
            mapper.update(null, new LambdaUpdateWrapper<Rule>()
                    .in(Rule::getSetId, setIds)
                    .set(Rule::getSetId, fallback == null ? null : fallback.getId()));
            setMapper.delete(new LambdaQueryWrapper<RuleSet>().eq(RuleSet::getCategoryId, id));
        }
        categoryMapper.deleteById(id);
    }

    @Transactional
    public RuleSet createSet(Long categoryId, String name, String description,
                             String groupCode, String leaseSegment) {
        if (categoryId == null || categoryMapper.selectById(categoryId) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分类不存在");
        }
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规则集名称必填");
        }
        GroupCode group = GroupCode.parse(groupCode);
        if (group == null) {
            group = GroupCode.OTHER;
        }
        LeaseSegment segment = LeaseSegment.parse(leaseSegment);
        if (group.isLease() && segment == null) {
            throw SegmentException.required("租赁规则集必须选择租赁条线（政府物业 / 集体物业）");
        }
        if (!group.isLease() && segment != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非租赁分组不能设置租赁条线");
        }
        RuleSet set = new RuleSet();
        set.setCategoryId(categoryId);
        set.setName(name.trim());
        set.setDescription(description);
        set.setScenario(group.scenario());
        set.setGroupCode(group.name());
        set.setLeaseSegment(segment == null ? null : segment.name());
        set.setCreatedAt(LocalDateTime.now());
        setMapper.insert(set);
        return set;
    }

    /**
     * 新规则没指定规则集时，按分组 + 条线归集。
     * 租赁规则必须落到同条线的规则集，找不到直接拒绝：未归集不是租赁规则的暂存区。
     */
    public void place(Rule r, String leaseSegment) {
        if (r.getSetId() != null) return;
        GroupCode group = GroupCode.ofScenario(r.getScenario());
        if (group.isLease()) {
            if (leaseSegment == null || leaseSegment.isBlank()) {
                throw SegmentException.required("租赁规则必须指定租赁条线（政府物业 / 集体物业）");
            }
            RuleSet leaseSet = setMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                    .eq(RuleSet::getGroupCode, group.name())
                    .eq(RuleSet::getScenario, group.scenario())
                    .eq(RuleSet::getLeaseSegment, leaseSegment)
                    .orderByAsc(RuleSet::getId)
                    .last("LIMIT 1"));
            if (leaseSet == null) {
                throw SegmentException.required("缺少「" + segmentLabel(leaseSegment) + "」规则集，规则无处归集，请先创建");
            }
            r.setSetId(leaseSet.getId());
            return;
        }
        RuleSet set = null;
        if (group != GroupCode.OTHER) {
            set = setMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                    .eq(RuleSet::getGroupCode, group.name())
                    .eq(RuleSet::getScenario, group.scenario())
                    .orderByAsc(RuleSet::getId)
                    .last("LIMIT 1"));
        }
        if (set == null) {
            set = setMapper.selectOne(new LambdaQueryWrapper<RuleSet>()
                    .eq(RuleSet::getName, "未归集")
                    .orderByAsc(RuleSet::getId)
                    .last("LIMIT 1"));
        }
        if (set != null) r.setSetId(set.getId());
    }

    @Transactional
    public Rule assign(Long id, Long setId) {
        if (setId == null || setMapper.selectById(setId) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规则集不存在");
        }
        RuleSet set = setMapper.selectById(setId);
        Rule r = get(id);
        requireSegmentMatch(r, set);
        r.setSetId(setId);
        mapper.updateById(r);
        return get(id);
    }

    /** 规则与规则集条线必须一致：租赁规则只能挂在同条线规则集下，未归集不再豁免。 */
    private void requireSegmentMatch(Rule r, RuleSet set) {
        if (set == null) {
            return;
        }
        if (!Objects.equals(r.getLeaseSegment(), set.getLeaseSegment())) {
            throw SegmentException.ruleMismatch("规则条线（" + segmentLabel(r.getLeaseSegment())
                    + "）与规则集条线（" + segmentLabel(set.getLeaseSegment()) + "）不一致");
        }
    }

    private static String segmentLabel(String segment) {
        return segment == null || segment.isBlank() ? "未标注条线" : LeaseSegment.valueOf(segment).label();
    }

    public List<Rule> list(String status) {
        LambdaQueryWrapper<Rule> q = new LambdaQueryWrapper<Rule>().orderByAsc(Rule::getCode);
        if (status != null && !status.isBlank()) {
            q.eq(Rule::getStatus, status);
        }
        List<Rule> list = mapper.selectList(q);
        attachSources(list);
        return list;
    }

    /** 列表接口批量装配出处，避免前端逐条查询；无出处的规则保留空列表。 */
    private void attachSources(List<Rule> list) {
        if (list.isEmpty()) return;
        List<Long> ids = list.stream().map(Rule::getId).toList();
        List<RuleSource> all = sourceMapper.selectList(new LambdaQueryWrapper<RuleSource>()
                .in(RuleSource::getRuleId, ids)
                .orderByAsc(RuleSource::getId));
        Map<Long, List<RuleSource>> byRule = new LinkedHashMap<>();
        for (RuleSource source : all) {
            byRule.computeIfAbsent(source.getRuleId(), key -> new ArrayList<>()).add(source);
        }
        Map<Long, Rule> rulesById = new LinkedHashMap<>();
        for (Rule rule : list) {
            List<RuleSource> sources = byRule.getOrDefault(rule.getId(), List.of());
            rule.setSources(sources);
            rule.setCheckHint(firstHint(sources));
            rulesById.put(rule.getId(), rule);
        }
        enrichSourceItems(all, rulesById);
    }

    /** 给每条出处定位对应条款项及其在 quote 内的区间，供前端默认只展示具体条款项。 */
    private void enrichSourceItems(List<RuleSource> sources, Map<Long, Rule> rulesById) {
        if (sources == null || sources.isEmpty()) return;
        List<Long> clauseIds = sources.stream().map(RuleSource::getClauseId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, List<ClauseItemExcerpt>> byClause = clauseIds.isEmpty() ? Map.of()
                : clauseItemExcerpts.byClauseIds(clauseIds).stream()
                        .filter(item -> item.getClauseId() != null)
                        .collect(Collectors.groupingBy(ClauseItemExcerpt::getClauseId));
        for (RuleSource source : sources) {
            Rule rule = rulesById == null ? null : rulesById.get(source.getRuleId());
            resolveSourceItem(source, rule, byClause.getOrDefault(source.getClauseId(), List.of()));
        }
    }

    private void resolveSourceItem(RuleSource source, Rule rule, List<ClauseItemExcerpt> items) {
        if (source == null || items == null || items.isEmpty()) return;
        String quote = source.getQuote();
        if (quote == null || quote.isBlank()) return;
        ClauseItemExcerpt matched = matchByEvidence(items, source.getEvidenceQuote());
        if (matched == null && rule != null && rule.getItemId() != null) {
            ClauseItemExcerpt own = items.stream()
                    .filter(item -> rule.getItemId().equals(item.getId()))
                    .findFirst().orElse(null);
            if (own != null && own.getItemText() != null
                    && (isPrimarySource(source) || quote.contains(own.getItemText()))) {
                matched = own;
            }
        }
        if (matched == null) {
            matched = items.stream()
                    .filter(item -> quote.equals(item.getItemText()))
                    .findFirst().orElse(null);
        }
        if (matched == null || matched.getItemText() == null || matched.getItemText().isBlank()) return;
        String itemText = matched.getItemText();
        int start = quote.indexOf(itemText);
        if (start < 0 && matched.getCharStart() != null && matched.getCharEnd() != null
                && matched.getCharStart() >= 0 && matched.getCharEnd() <= quote.length()
                && quote.substring(matched.getCharStart(), matched.getCharEnd()).equals(itemText)) {
            start = matched.getCharStart();
        }
        if (start < 0) return;
        source.setItemText(itemText);
        source.setItemStart(start);
        source.setItemEnd(start + itemText.length());
    }

    /** 模型引用逐字摘自条款项，优先用它锁定具体项；多处包含时取最窄的一项。 */
    private static ClauseItemExcerpt matchByEvidence(List<ClauseItemExcerpt> items, String evidenceQuote) {
        if (evidenceQuote == null || evidenceQuote.isBlank()) return null;
        String evidence = compact(evidenceQuote);
        if (evidence.isEmpty()) return null;
        return items.stream()
                .filter(item -> item.getItemText() != null && !item.getItemText().isBlank())
                .filter(item -> compact(item.getItemText()).contains(evidence))
                .min(Comparator.comparingInt((ClauseItemExcerpt item) -> item.getItemText().length())
                        .thenComparing(ClauseItemExcerpt::getId, Comparator.nullsLast(Long::compareTo)))
                .orElse(null);
    }

    private static boolean isPrimarySource(RuleSource source) {
        String role = source.getSourceRole();
        return role == null || role.isBlank() || "PRIMARY".equals(role);
    }

    private static String compact(String text) {
        return text == null ? "" : text.replaceAll("[\\s\\u3000]", "");
    }

    private static String firstHint(List<RuleSource> sources) {
        for (RuleSource source : sources) {
            if (source != null && source.getCheckHint() != null && !source.getCheckHint().isBlank()) {
                return source.getCheckHint();
            }
        }
        return null;
    }

    private String currentSourceHint(Long ruleId) {
        if (ruleId == null) return null;
        List<RuleSource> list = sourceMapper.selectList(new LambdaQueryWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, ruleId)
                .orderByAsc(RuleSource::getId));
        if (list == null) return null;
        return firstHint(list);
    }

    /** 核查提示落 rule_source.check_hint：黄灯写入提示，红灯清空。 */
    private void syncSourceHint(Long ruleId, String hint) {
        if (ruleId == null) return;
        sourceMapper.update(null, new LambdaUpdateWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, ruleId)
                .set(RuleSource::getCheckHint, hint));
    }

    public Rule get(Long id) {
        Rule r = mapper.selectById(id);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "规则不存在");
        return r;
    }

    /** 规则出处：保留政策、章节、条款、页码和原文片段，供规则详情与审计追溯。 */
    public List<RuleSource> sources(Long ruleId) {
        Rule rule = get(ruleId);
        List<RuleSource> list = sourceMapper.selectList(new LambdaQueryWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, ruleId)
                .orderByAsc(RuleSource::getId));
        Map<Long, Rule> rulesById = new LinkedHashMap<>();
        rulesById.put(rule.getId(), rule);
        enrichSourceItems(list, rulesById);
        return list;
    }

    @Transactional
    public Rule create(Rule r) {
        r.setId(null);
        if (r.getStatus() == null) r.setStatus("draft");
        if (r.getEnabled() == null) r.setEnabled(true);
        if (r.getVersion() == null) r.setVersion(1L);
        resolveSegment(r);
        place(r, r.getLeaseSegment());
        boolean reviewRequired = RuleReviewPolicy.require(r.getReviewRequired(), "规则");
        String hint = RuleReviewPolicy.requireHint(reviewRequired, r.getCheckHint(), "规则");
        r.setReviewRequired(reviewRequired);
        r.setCheckHint(hint);
        mapper.insert(r);
        if (hint != null) {
            syncSourceHint(r.getId(), hint);
        }
        evalService.invalidate();
        log.info("rule created id={} code={} reviewRequired={} status={} segment={}",
                r.getId(), r.getCode(), r.getReviewRequired(), r.getStatus(), r.getLeaseSegment());
        return r;
    }

    /**
     * 手工创建时的条线归属：指定了规则集就以规则集为准（自带条线不一致直接 400）；
     * 租赁规则最终没有条线一律 400，不允许默认政府/集体，也不允许无条线租赁规则入库。
     */
    private void resolveSegment(Rule r) {
        if (r.getSetId() != null) {
            RuleSet set = setMapper.selectById(r.getSetId());
            if (set == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "规则集不存在");
            }
            if (r.getLeaseSegment() == null || r.getLeaseSegment().isBlank()) {
                r.setLeaseSegment(set.getLeaseSegment());
            }
            requireSegmentMatch(r, set);
        }
        if (LeaseSegment.isLease(r.getScenario())
                && (r.getLeaseSegment() == null || r.getLeaseSegment().isBlank())) {
            throw SegmentException.required("租赁规则必须指定租赁条线（政府物业 / 集体物业）");
        }
    }

    @Transactional
    public Rule update(Long id, Rule in) {
        Rule r = get(id);
        if (in.getName() != null) r.setName(in.getName());
        if (in.getDsl() != null) r.setDsl(in.getDsl());
        if (in.getClauseRef() != null) r.setClauseRef(in.getClauseRef());
        Boolean raw = in.getReviewRequired() != null ? in.getReviewRequired() : r.getReviewRequired();
        boolean reviewRequired = RuleReviewPolicy.require(raw, "规则");
        String hint = in.getCheckHint() != null ? in.getCheckHint() : currentSourceHint(r.getId());
        String normalizedHint = RuleReviewPolicy.requireHint(reviewRequired, hint, "规则");
        r.setReviewRequired(reviewRequired);
        r.setCheckHint(normalizedHint);
        r.touch();
        mapper.updateById(r);
        syncSourceHint(r.getId(), normalizedHint);
        evalService.invalidate();
        log.info("rule updated id={} code={} version={}", r.getId(), r.getCode(), r.getVersion());
        return r;
    }

    @Transactional
    public void remove(Long id) {
        Rule r = get(id);
        mapper.deleteById(r.getId());
        evalService.invalidate();
        log.info("rule deleted id={} code={}", id, r.getCode());
    }

    /** 启停（热更新：下一次评估自动重编译） */
    @Transactional
    public Rule toggle(Long id) {
        Rule r = get(id);
        r.setEnabled(!Boolean.TRUE.equals(r.getEnabled()));
        r.touch();
        mapper.updateById(r);
        evalService.invalidate();
        log.info("rule toggle id={} code={} enabled={}", r.getId(), r.getCode(), r.getEnabled());
        return r;
    }

    /** 草稿状态流转：trial试跑 / publish发布 / reject驳回（发布须人工审批，M2接入门禁记录） */
    @Transactional
    public Rule transition(Long id, String action) {
        Rule r = get(id);
        String target = switch (action) {
            case "trial" -> "trial";
            case "publish" -> "published";
            case "reject" -> "rejected";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的动作: " + action);
        };
        if ("published".equals(target)) {
            // 发布前校验条线：租赁规则必须有条线，且不能挂在另一条线的规则集下
            if (LeaseSegment.isLease(r.getScenario())
                    && (r.getLeaseSegment() == null || r.getLeaseSegment().isBlank())) {
                throw SegmentException.required("租赁规则必须指定租赁条线（政府物业 / 集体物业）才能发布");
            }
            requireSegmentMatch(r, r.getSetId() == null ? null : setMapper.selectById(r.getSetId()));
            boolean reviewRequired = RuleReviewPolicy.require(r.getReviewRequired(), "规则");
            String hint = r.getCheckHint() != null ? r.getCheckHint() : currentSourceHint(r.getId());
            String normalizedHint = RuleReviewPolicy.requireHint(reviewRequired, hint, "规则");
            r.setReviewRequired(reviewRequired);
            r.setCheckHint(normalizedHint);
            syncSourceHint(r.getId(), normalizedHint);
            RuleLayerSupport.inherit(r, tierResolver);
        }
        r.setStatus(target);
        r.touch();
        mapper.updateById(r);
        evalService.invalidate();
        log.info("rule transition id={} code={} action={} status={}", r.getId(), r.getCode(), action, target);
        return r;
    }
}
