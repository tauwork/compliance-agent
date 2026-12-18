package com.pcmvp.rule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleReview;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleReviewMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class RuleReviewService {

    private final RuleReviewMapper reviews;
    private final RuleMapper rules;
    private final RuleSourceMapper sources;
    private final DroolsEvalService eval;
    private final ObjectProvider<ReviewMergeAdvisor> mergeAdvisor;
    @Autowired(required = false)
    private RuleTierResolver tierResolver;
    @Autowired(required = false)
    private ContentEquivalence contentEquivalence;

    public RuleReviewService(RuleReviewMapper reviews, RuleMapper rules,
                             RuleSourceMapper sources, DroolsEvalService eval,
                             ObjectProvider<ReviewMergeAdvisor> mergeAdvisor) {
        this.reviews = reviews;
        this.rules = rules;
        this.sources = sources;
        this.eval = eval;
        this.mergeAdvisor = mergeAdvisor;
    }

    /** 测试/非 Spring 场景可显式注入层级解析器；生产由 Spring 注入。 */
    void setTierResolver(RuleTierResolver tierResolver) {
        this.tierResolver = tierResolver;
    }

    /** 测试/非 Spring 场景可显式注入内容等价判定；生产由 Spring 注入。 */
    void setContentEquivalence(ContentEquivalence contentEquivalence) {
        this.contentEquivalence = contentEquivalence;
    }

    /** 已解决指纹：条线已并入指纹公式，另一条线的已驳回/已合并不会压掉本条线同指纹的新规则。 */
    public Set<String> resolvedFingerprints() {
        return reviews.selectList(new LambdaQueryWrapper<RuleReview>()
                        .eq(RuleReview::getStatus, "resolved"))
                .stream().map(RuleReview::getFingerprint).collect(Collectors.toSet());
    }

    @Transactional
    public void replacePending(Long policyId, List<RuleReview> fresh) {
        reviews.delete(new LambdaQueryWrapper<RuleReview>()
                .eq(RuleReview::getPolicyId, policyId)
                .eq(RuleReview::getStatus, "pending"));
        for (RuleReview row : fresh) {
            RuleReview existing = reviews.selectOne(new LambdaQueryWrapper<RuleReview>()
                    .eq(RuleReview::getFingerprint, row.getFingerprint())
                    .last("LIMIT 1"));
            if (existing != null) {
                continue;
            }
            row.setStatus("pending");
            row.setPolicyId(policyId);
            row.setCreatedAt(LocalDateTime.now());
            reviews.insert(row);
        }
    }

    public List<Map<String, Object>> list(Long policyId, String status) {
        LambdaQueryWrapper<RuleReview> query = new LambdaQueryWrapper<RuleReview>()
                .ne(RuleReview::getDecisionType, "memory")
                .orderByAsc(RuleReview::getId);
        if (policyId != null) {
            query.eq(RuleReview::getPolicyId, policyId);
        }
        if (status != null && !status.isBlank() && !"all".equals(status)) {
            query.eq(RuleReview::getStatus, status);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (RuleReview row : reviews.selectList(query)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("decisionType", row.getDecisionType());
            item.put("status", row.getStatus());
            item.put("resolution", row.getResolution());
            item.put("scopeLabel", row.getScopeLabel());
            item.put("scenario", reviewScenario(row));
            item.put("leaseSegment", reviewLeaseSegment(row));
            item.put("policyId", row.getPolicyId());
            item.put("itemId", row.getItemId());
            item.put("otherItemId", row.getOtherItemId());
            item.put("clauseNo", row.getClauseNo());
            item.put("itemText", row.getItemText());
            item.put("proposedDsl", row.getProposedDsl());
            item.put("proposedName", row.getProposedName());
            item.put("proposedReviewRequired", row.getProposedReviewRequired());
            item.put("detail", row.getDetail());
            item.put("checkHint", row.getCheckHint());
            item.put("proposedCheckHint", row.getCheckHint());
            item.put("publishedRuleId", row.getPublishedRuleId());
            item.put("draftRuleId", row.getDraftRuleId());
            item.put("otherRuleId", row.getOtherRuleId());
            Long leftId = row.getPublishedRuleId();
            Long rightId = row.getOtherRuleId() != null ? row.getOtherRuleId() : row.getDraftRuleId();
            if ("new_rule".equals(row.getDecisionType())) {
                leftId = null;
                rightId = row.getDraftRuleId();
            }
            if ("update".equals(row.getDecisionType())) {
                rightId = null;
            }
            if ("conflict".equals(row.getDecisionType()) && leftId == null) {
                leftId = row.getDraftRuleId();
            }
            item.put("left", brief(leftId));
            item.put("right", brief(rightId));
            if ("coverage".equals(row.getDecisionType())) {
                Rule wider = widerRuleOf(row);
                Rule narrower = row.getOtherRuleId() == null ? null : rules.selectById(row.getOtherRuleId());
                if (wider != null && narrower != null && "published".equals(wider.getStatus())
                        && sameLayer(wider, narrower)) {
                    item.put("left", brief(wider.getId()));
                    item.put("right", brief(narrower.getId()));
                    Map<String, Object> merge = new LinkedHashMap<>();
                    merge.put("mergeable", true);
                    merge.put("kind", "PUBLISHED");
                    merge.put("relation", "LOOSER");
                    merge.put("candidate", brief(wider.getId()));
                    merge.put("defaultAction", "merge_into");
                    item.put("merge", merge);
                }
            }
            out.add(item);
        }
        mergeAdvisor.ifAvailable(advisor -> advisor.annotate(out));
        return out;
    }

    /** 已发布规则退回草稿：停用并生成一条待审核新规则待办，供重新审核发布或驳回。 */
    @Transactional
    public Rule withdrawToDraft(Long id) {
        Rule rule = id == null ? null : rules.selectById(id);
        if (rule == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "规则不存在");
        }
        if (!"published".equals(rule.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "只有已发布规则可以退回草稿");
        }
        Long pendingRefs = reviews.selectCount(new LambdaQueryWrapper<RuleReview>()
                .eq(RuleReview::getStatus, "pending")
                .and(w -> w.eq(RuleReview::getPublishedRuleId, id)
                        .or().eq(RuleReview::getOtherRuleId, id)
                        .or().eq(RuleReview::getDraftRuleId, id)));
        if (pendingRefs != null && pendingRefs > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该规则仍被待审核事项引用，请先处理相关审核事项");
        }
        rule.setStatus("draft");
        rule.setEnabled(false);
        rule.touch();
        rules.updateById(rule);

        RuleReview row = new RuleReview();
        row.setFingerprint(RuleCanonical.fingerprint("draft",
                rule.getLeaseSegment() == null ? "" : rule.getLeaseSegment(),
                String.valueOf(rule.getId()), String.valueOf(rule.getVersion())));
        row.setDecisionType("new_rule");
        row.setStatus("pending");
        row.setScenario(rule.getScenario());
        row.setDraftRuleId(rule.getId());
        row.setItemId(rule.getItemId());
        row.setClauseId(rule.getClauseId());
        row.setClauseNo(rule.getClauseRef());
        RuleSource source = primarySource(rule.getId());
        if (source != null) {
            if (source.getClauseId() != null) row.setClauseId(source.getClauseId());
            if (source.getClauseNo() != null && !source.getClauseNo().isBlank()) row.setClauseNo(source.getClauseNo());
            String text = source.getEvidenceQuote() != null && !source.getEvidenceQuote().isBlank()
                    ? source.getEvidenceQuote() : source.getQuote();
            if (text != null) row.setItemText(text.length() <= 500 ? text : text.substring(0, 500));
        }
        row.setProposedDsl(rule.getDsl());
        row.setProposedName(rule.getName());
        row.setProposedReviewRequired(rule.getReviewRequired());
        if (source != null && source.getCheckHint() != null && !source.getCheckHint().isBlank()) {
            row.setCheckHint(source.getCheckHint());
        }
        row.setDetail("已发布规则退回草稿，重新审核");
        row.setCreatedAt(LocalDateTime.now());
        reviews.insert(row);
        eval.invalidate();
        return rule;
    }

    private RuleSource primarySource(Long ruleId) {
        List<RuleSource> list = sources.selectList(new LambdaQueryWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, ruleId)
                .orderByAsc(RuleSource::getId)
                .last("LIMIT 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /** targetRuleId 用于审核阶段的合并处理（并入已发布 / 替换现行）。 */
    @Transactional
    public RuleReview resolve(Long id, String resolution, Long targetRuleId) {
        RuleReview row = reviews.selectById(id);
        if (row == null || "memory".equals(row.getDecisionType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "待办不存在");
        }
        if (!"pending".equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这张待办已经处理过");
        }
        switch (row.getDecisionType()) {
            case "conflict" -> resolveConflict(row, resolution);
            case "update" -> resolveUpdate(row, resolution);
            case "new_rule" -> resolveNew(row, resolution, targetRuleId);
            case "coverage" -> resolveCoverage(row, resolution, targetRuleId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的待办");
        }
        row.setStatus("resolved");
        row.setResolution(resolution);
        row.setResolvedAt(LocalDateTime.now());
        reviews.updateById(row);
        eval.invalidate();
        return row;
    }

    private void resolveConflict(RuleReview row, String resolution) {
        Rule left = must(row.getPublishedRuleId() != null ? row.getPublishedRuleId() : row.getDraftRuleId());
        Rule right = must(row.getOtherRuleId() != null ? row.getOtherRuleId() : row.getDraftRuleId());
        if ("pick_left".equals(resolution)) {
            publish(left, null);
            retire(right);
            rememberReject(row, right);
        } else if ("pick_right".equals(resolution)) {
            publish(right, null);
            retire(left);
            rememberReject(row, left);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择采用哪一条");
        }
    }

    private void resolveUpdate(RuleReview row, String resolution) {
        Rule published = must(row.getPublishedRuleId());
        if ("keep_published".equals(resolution)) {
            return;
        }
        if (!"replace".equals(resolution)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请保留现行标准或替换为新标准");
        }
        Boolean raw = row.getProposedReviewRequired() != null
                ? row.getProposedReviewRequired() : published.getReviewRequired();
        boolean reviewRequired = RuleReviewPolicy.require(raw, "规则");
        String hintCandidate = row.getCheckHint() != null ? row.getCheckHint() : currentSourceHint(published.getId());
        String hint = RuleReviewPolicy.requireHint(reviewRequired, hintCandidate, "规则");
        published.setDsl(row.getProposedDsl());
        if (row.getProposedName() != null && !row.getProposedName().isBlank()) {
            published.setName(row.getProposedName());
        }
        published.setReviewRequired(reviewRequired);
        published.touch();
        rules.updateById(published);
        // 例外核查提示随替换落库：需人工复核写入提示，确定违规清空
        syncSourceHint(published.getId(), hint);
    }

    private void resolveNew(RuleReview row, String resolution, Long targetRuleId) {
        Rule draft = must(row.getDraftRuleId());
        if (!"draft".equals(draft.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "草稿已不在待审核状态，请刷新后重试");
        }
        if ("approve".equals(resolution)) {
            publish(draft, row.getCheckHint());
        } else if ("reject".equals(resolution)) {
            retire(draft);
        } else if ("merge_into".equals(resolution)) {
            Rule target = mustPublishedTarget(targetRuleId);
            requireSameLayer(draft, target);
            boolean draftReview = RuleReviewPolicy.require(draft.getReviewRequired(), "规则");
            boolean targetReview = RuleReviewPolicy.require(target.getReviewRequired(), "规则");
            if (draftReview != targetReview) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "命中后处置不同，不能直接并入，请选择发布为分支或替换现行");
            }
            RuleStrictness.Relation relation = RuleStrictness.compare(draft.getDsl(), draftReview,
                    target.getDsl(), targetReview, contentEquivalence);
            if (relation != RuleStrictness.Relation.EQUAL && relation != RuleStrictness.Relation.LOOSER) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "新规则比已发布规则更严或不可比较，不能直接并入，请选择发布为分支或替换现行");
            }
            absorbSources(draft, target, relation.name(), row);
            markMerged(draft, target.getId());
            closeRelatedPending(draft.getId(), "merge_into", row.getId());
        } else if ("replace_published".equals(resolution)) {
            Rule target = mustPublishedTarget(targetRuleId);
            requireSameLayer(draft, target);
            Boolean raw = draft.getReviewRequired() != null
                    ? draft.getReviewRequired() : row.getProposedReviewRequired();
            boolean reviewRequired = RuleReviewPolicy.require(raw, "规则");
            String hintCandidate = row.getCheckHint() != null ? row.getCheckHint()
                    : (draft.getCheckHint() != null ? draft.getCheckHint() : currentSourceHint(draft.getId()));
            String hint = RuleReviewPolicy.requireHint(reviewRequired, hintCandidate, "规则");
            target.setDsl(draft.getDsl());
            if (draft.getName() != null && !draft.getName().isBlank()) {
                target.setName(draft.getName());
            }
            target.setReviewRequired(reviewRequired);
            if (draft.getClauseRef() != null && !draft.getClauseRef().isBlank()) {
                target.setClauseRef(draft.getClauseRef());
            }
            target.touch();
            rules.updateById(target);
            absorbSources(draft, target, "STRICTER", row);
            syncSourceHint(target.getId(), hint);
            markMerged(draft, target.getId());
            closeRelatedPending(draft.getId(), "replace_published", row.getId());
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请通过、驳回或选择合并处理");
        }
    }

    /** 同批待审核草稿直接合并：保留项仍待审核，其余草稿并入保留项并关闭各自待办。 */
    @Transactional
    public Map<String, Object> mergeDrafts(Long keeperRuleId, List<Long> absorbedRuleIds) {
        if (keeperRuleId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少保留规则");
        }
        Rule keeper = must(keeperRuleId);
        if (!"draft".equals(keeper.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "保留规则已不在草稿状态，请刷新后重试");
        }
        Set<Long> absorbed = new LinkedHashSet<>();
        if (absorbedRuleIds != null) {
            for (Long id : absorbedRuleIds) {
                if (id != null && !Objects.equals(id, keeperRuleId)) absorbed.add(id);
            }
        }
        if (absorbed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要并入的草稿规则");
        }
        List<Long> mergedIds = new ArrayList<>();
        for (Long id : absorbed) {
            Rule draft = must(id);
            if (!"draft".equals(draft.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "待并入规则已变化，请刷新后重试：" + draft.getCode());
            }
            RuleReview pending = reviews.selectOne(new LambdaQueryWrapper<RuleReview>()
                    .eq(RuleReview::getStatus, "pending")
                    .eq(RuleReview::getDraftRuleId, id)
                    .orderByAsc(RuleReview::getId)
                    .last("LIMIT 1"));
            requireSameLayer(draft, keeper);
            boolean draftReview = RuleReviewPolicy.require(draft.getReviewRequired(), "规则");
            boolean keeperReview = RuleReviewPolicy.require(keeper.getReviewRequired(), "规则");
            if (draftReview != keeperReview) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "待并入规则与保留规则命中后处置不同，不能并入：" + draft.getCode());
            }
            RuleStrictness.Relation relation = RuleStrictness.compare(draft.getDsl(), draftReview,
                    keeper.getDsl(), keeperReview, contentEquivalence);
            if (relation != RuleStrictness.Relation.EQUAL && relation != RuleStrictness.Relation.LOOSER) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "待并入规则比保留规则更严或不可比较，不能并入：" + draft.getCode());
            }
            absorbSources(draft, keeper, relation.name(), pending);
            markMerged(draft, keeper.getId());
            List<RuleReview> related = reviews.selectList(new LambdaQueryWrapper<RuleReview>()
                    .eq(RuleReview::getStatus, "pending")
                    .and(w -> w.eq(RuleReview::getDraftRuleId, id).or().eq(RuleReview::getOtherRuleId, id)));
            for (RuleReview other : related) {
                other.setStatus("resolved");
                other.setResolution("merge_drafts");
                other.setResolvedAt(LocalDateTime.now());
                reviews.updateById(other);
            }
            mergedIds.add(id);
        }
        eval.invalidate();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("keeperRuleId", keeperRuleId);
        out.put("mergedRuleIds", mergedIds);
        out.put("changed", mergedIds.size());
        return out;
    }

    /** 草稿已被并入后，关闭其他仍指向它的待办，避免审核页残留孤儿卡片。 */
    private void closeRelatedPending(Long ruleId, String resolution, Long exceptReviewId) {
        if (ruleId == null) return;
        List<RuleReview> related = reviews.selectList(new LambdaQueryWrapper<RuleReview>()
                .eq(RuleReview::getStatus, "pending")
                .and(w -> w.eq(RuleReview::getDraftRuleId, ruleId).or().eq(RuleReview::getOtherRuleId, ruleId)));
        for (RuleReview other : related) {
            if (exceptReviewId != null && exceptReviewId.equals(other.getId())) continue;
            other.setStatus("resolved");
            other.setResolution(resolution);
            other.setResolvedAt(LocalDateTime.now());
            reviews.updateById(other);
        }
    }

    private void resolveCoverage(RuleReview row, String resolution, Long targetRuleId) {
        if (!"merge_into".equals(resolution)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请将条件更窄的规则并入更宽的已发布规则");
        }
        Rule target = mustPublishedTarget(targetRuleId);
        Rule wider = widerRuleOf(row);
        if (wider == null || !Objects.equals(wider.getId(), target.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "合并目标与待办不一致，请刷新后重试");
        }
        Rule narrower = must(row.getOtherRuleId());
        requireSameLayer(narrower, target);
        if (Boolean.FALSE.equals(narrower.getEffective()) || narrower.getMergedInto() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "待并入规则已处理，请刷新后重试");
        }
        boolean narrowerReview = RuleReviewPolicy.require(narrower.getReviewRequired(), "规则");
        boolean targetReview = RuleReviewPolicy.require(target.getReviewRequired(), "规则");
        if (narrowerReview != targetReview) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "命中后处置不同，不能并入");
        }
        RuleStrictness.Relation relation = RuleStrictness.compare(narrower.getDsl(), narrowerReview,
                target.getDsl(), targetReview, contentEquivalence);
        if (relation != RuleStrictness.Relation.EQUAL && relation != RuleStrictness.Relation.LOOSER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "待并入规则不比目标规则更窄，不能并入");
        }
        absorbSources(narrower, target, relation.name(), row);
        markMerged(narrower, target.getId());
        closeRelatedPending(narrower.getId(), "merge_into", row.getId());
    }

    private Rule widerRuleOf(RuleReview row) {
        Long widerId = row.getPublishedRuleId() != null ? row.getPublishedRuleId() : row.getDraftRuleId();
        return widerId == null ? null : rules.selectById(widerId);
    }

    private void rememberReject(RuleReview row, Rule loser) {
        String canon = RuleCanonical.of(loser.getDsl());
        String fingerprint = RuleCanonical.fingerprint("reject",
                loser.getLeaseSegment() == null ? "" : loser.getLeaseSegment(),
                canon, RuleReviewPolicy.legacyFingerprintToken(loser.getReviewRequired()));
        if (reviews.selectCount(new LambdaQueryWrapper<RuleReview>()
                .eq(RuleReview::getFingerprint, fingerprint)) > 0) {
            return;
        }
        RuleReview memory = new RuleReview();
        memory.setFingerprint(fingerprint);
        memory.setDecisionType("memory");
        memory.setStatus("resolved");
        memory.setResolution("reject");
        memory.setPolicyId(row.getPolicyId());
        memory.setScenario(row.getScenario());
        memory.setCreatedAt(LocalDateTime.now());
        memory.setResolvedAt(LocalDateTime.now());
        reviews.insert(memory);
    }

    /** 发布动作：校验命中后处置与 checkHint 一致性，并同步 rule_source.check_hint。 */
    private void publish(Rule rule, String hintCandidate) {
        boolean reviewRequired = RuleReviewPolicy.require(rule.getReviewRequired(), "规则");
        String rawHint = hintCandidate != null ? hintCandidate
                : (rule.getCheckHint() != null ? rule.getCheckHint() : currentSourceHint(rule.getId()));
        String hint = RuleReviewPolicy.requireHint(reviewRequired, rawHint, "规则");
        rule.setReviewRequired(reviewRequired);
        RuleLayerSupport.inherit(rule, tierResolver);
        rule.setStatus("published");
        rule.setEnabled(true);
        rule.touch();
        rules.updateById(rule);
        syncSourceHint(rule.getId(), hint);
    }

    private String currentSourceHint(Long ruleId) {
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

    private void syncSourceHint(Long ruleId, String hint) {
        if (ruleId == null) return;
        sources.update(null, new LambdaUpdateWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, ruleId)
                .set(RuleSource::getCheckHint, hint));
    }

    private void retire(Rule rule) {
        if ("published".equals(rule.getStatus())) {
            rule.setEnabled(false);
        } else {
            rule.setStatus("rejected");
            rule.setEnabled(false);
        }
        rule.touch();
        rules.updateById(rule);
    }

    private void requireSameLayer(Rule left, Rule right) {
        if (!sameLayer(left, right)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "跨层规则不能合并：公共规则只能并公共规则，公司规则只能并同一公司制度");
        }
    }

    /** 公共只并公共，公司只并同公司；归属缺失的公司规则不参与跨主体合并。 */
    private boolean sameLayer(Rule left, Rule right) {
        Layer a = layer(left);
        Layer b = layer(right);
        if (!Objects.equals(a.tier(), b.tier())) return false;
        if (RuleMergeKey.PUBLIC.equals(a.tier())) return true;
        return a.owner() != null && Objects.equals(a.owner(), b.owner());
    }

    private Layer layer(Rule rule) {
        if (rule == null) return new Layer(RuleMergeKey.PUBLIC, null);
        String owner = trim(rule.getOwnerCompanyKey());
        if (owner == null && tierResolver != null) {
            owner = trim(tierResolver.ownerCompanyKey(rule));
        }
        String tier = trim(rule.getTier());
        if (tier == null) tier = RuleMergeKey.tier(owner);
        tier = tier.toUpperCase(java.util.Locale.ROOT);
        if (RuleMergeKey.PUBLIC.equals(tier)) owner = null;
        return new Layer(tier, owner);
    }

    private static String trim(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private record Layer(String tier, String owner) {
    }

    private Rule mustPublishedTarget(Long targetRuleId) {
        if (targetRuleId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少要合并到的已发布规则");
        }
        Rule target = rules.selectById(targetRuleId);
        if (target == null || !"published".equals(target.getStatus())
                || !Boolean.TRUE.equals(target.getEnabled())
                || Boolean.FALSE.equals(target.getEffective())
                || target.getMergedInto() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "目标已发布规则已变化，请刷新后重试");
        }
        return target;
    }

    private void markMerged(Rule draft, Long targetId) {
        draft.setStatus("merged");
        draft.setEnabled(false);
        draft.setEffective(false);
        draft.setMergedInto(targetId);
        draft.touch();
        rules.updateById(draft);
    }

    /** 把来源草稿的出处挂到目标规则上，作为纳入依据（sourceRole=INCLUDED）。 */
    private void absorbSources(Rule from, Rule to, String relation, RuleReview fallback) {
        List<RuleSource> list = sources.selectList(new LambdaQueryWrapper<RuleSource>()
                .eq(RuleSource::getRuleId, from.getId())
                .orderByAsc(RuleSource::getId));
        if (list.isEmpty()) {
            RuleSource source = new RuleSource();
            source.setRuleId(to.getId());
            source.setPolicyId(fallback == null ? null : fallback.getPolicyId());
            source.setClauseId(fallback != null && fallback.getClauseId() != null
                    ? fallback.getClauseId() : from.getClauseId());
            source.setClauseNo(fallback != null ? fallback.getClauseNo() : from.getClauseRef());
            source.setQuote(fallback != null && fallback.getItemText() != null
                    ? fallback.getItemText() : from.getEvidenceQuote());
            source.setSourceRole("INCLUDED");
            source.setRelation(relation);
            source.setGenerationMode("review-merge");
            if (RuleReviewPolicy.requiresReview(to.getReviewRequired())) {
                String hint = fallback != null && fallback.getCheckHint() != null && !fallback.getCheckHint().isBlank()
                        ? fallback.getCheckHint() : from.getCheckHint();
                source.setCheckHint(RuleReviewPolicy.normalizeHint(to.getReviewRequired(), hint));
            }
            source.setCreatedAt(LocalDateTime.now());
            sources.insert(source);
            return;
        }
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
            RuleSource copy = new RuleSource();
            copy.setRuleId(to.getId());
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
            copy.setSourceFileId(source.getSourceFileId());
            copy.setContentHash(source.getContentHash());
            copy.setGenerationMode(source.getGenerationMode());
            copy.setPromptVersion(source.getPromptVersion());
            copy.setSourceRole("INCLUDED");
            copy.setRelation(relation);
            if (RuleReviewPolicy.requiresReview(to.getReviewRequired())) {
                String hint = source.getCheckHint() != null && !source.getCheckHint().isBlank()
                        ? source.getCheckHint()
                        : (fallback != null ? fallback.getCheckHint() : from.getCheckHint());
                copy.setCheckHint(RuleReviewPolicy.normalizeHint(to.getReviewRequired(), hint));
            }
            copy.setCreatedAt(LocalDateTime.now());
            sources.insert(copy);
        }
    }

    private String reviewScenario(RuleReview row) {
        if (row.getScenario() != null && !row.getScenario().isBlank()) {
            return row.getScenario();
        }
        for (Long id : referencedRuleIds(row)) {
            Rule rule = rules.selectById(id);
            if (rule != null && rule.getScenario() != null && !rule.getScenario().isBlank()) {
                return rule.getScenario();
            }
        }
        return null;
    }

    private String reviewLeaseSegment(RuleReview row) {
        for (Long id : referencedRuleIds(row)) {
            Rule rule = rules.selectById(id);
            if (rule != null && rule.getLeaseSegment() != null && !rule.getLeaseSegment().isBlank()) {
                return rule.getLeaseSegment();
            }
        }
        return null;
    }

    private List<Long> referencedRuleIds(RuleReview row) {
        List<Long> ids = new ArrayList<>();
        if (row.getPublishedRuleId() != null) {
            ids.add(row.getPublishedRuleId());
        }
        if (row.getDraftRuleId() != null) {
            ids.add(row.getDraftRuleId());
        }
        if (row.getOtherRuleId() != null) {
            ids.add(row.getOtherRuleId());
        }
        return ids;
    }

    private Rule must(Long id) {
        Rule rule = id == null ? null : rules.selectById(id);
        if (rule == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "待办指向的规则已经不在");
        }
        return rule;
    }

    private Map<String, Object> brief(Long id) {
        if (id == null) {
            return null;
        }
        Rule rule = rules.selectById(id);
        if (rule == null) {
            return null;
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", rule.getId());
        item.put("code", rule.getCode());
        item.put("name", rule.getName());
        item.put("reviewRequired", rule.getReviewRequired());
        item.put("status", rule.getStatus());
        item.put("dsl", rule.getDsl());
        item.put("clauseRef", rule.getClauseRef());
        item.put("itemId", rule.getItemId());
        return item;
    }
}
