package com.pcmvp.rule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleBasis;
import com.pcmvp.rule.domain.RuleReview;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleBasisMapper;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleReviewMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.springframework.beans.factory.ObjectProvider;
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
    private final RuleBasisMapper bases;
    private final RuleMapper rules;
    private final RuleSourceMapper sources;
    private final DroolsEvalService eval;
    private final DecisionViewCatalog catalog;
    private final ObjectProvider<ReviewMergeAdvisor> mergeAdvisor;

    public RuleReviewService(RuleReviewMapper reviews, RuleBasisMapper bases, RuleMapper rules,
                             RuleSourceMapper sources, DroolsEvalService eval, DecisionViewCatalog catalog,
                             ObjectProvider<ReviewMergeAdvisor> mergeAdvisor) {
        this.reviews = reviews;
        this.bases = bases;
        this.rules = rules;
        this.sources = sources;
        this.eval = eval;
        this.catalog = catalog;
        this.mergeAdvisor = mergeAdvisor;
    }

    /** 已解决指纹：条线已并入指纹公式，另一条线的已驳回/已合并不会压掉本条线同指纹的新规则。 */
    public Set<String> resolvedFingerprints() {
        return reviews.selectList(new LambdaQueryWrapper<RuleReview>()
                        .eq(RuleReview::getStatus, "resolved"))
                .stream().map(RuleReview::getFingerprint).collect(Collectors.toSet());
    }

    public List<RuleBasis> basesForPolicy(Long policyId) {
        return bases.selectList(new LambdaQueryWrapper<RuleBasis>().eq(RuleBasis::getPolicyId, policyId));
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
            item.put("proposedSeverity", row.getProposedSeverity());
            item.put("detail", row.getDetail());
            item.put("checkHint", row.getCheckHint());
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
            if ("add_basis".equals(row.getDecisionType())) {
                // 已有规则可能以草稿身份生成待办、之后才发布：回退到 draftRuleId 作为左侧规则
                leftId = row.getPublishedRuleId() != null ? row.getPublishedRuleId() : row.getDraftRuleId();
                rightId = null;
            }
            item.put("left", brief(leftId));
            item.put("right", brief(rightId));
            out.add(item);
        }
        mergeAdvisor.ifAvailable(advisor -> advisor.annotate(out));
        return out;
    }

    /** resolution 触发发布时，受目录约束的场景必须带判定点（decisionPoint），角色选填。 */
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
        row.setProposedSeverity(rule.getSeverity());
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

    @Transactional
    public RuleReview resolve(Long id, String resolution, String decisionPoint, String decisionRole) {
        return resolve(id, resolution, decisionPoint, decisionRole, null);
    }

    /** targetRuleId 用于审核阶段的合并处理（并入已发布 / 替换现行）。 */
    @Transactional
    public RuleReview resolve(Long id, String resolution, String decisionPoint, String decisionRole,
                             Long targetRuleId) {
        RuleReview row = reviews.selectById(id);
        if (row == null || "memory".equals(row.getDecisionType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "待办不存在");
        }
        if (!"pending".equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这张待办已经处理过");
        }
        switch (row.getDecisionType()) {
            case "conflict" -> resolveConflict(row, resolution, decisionPoint, decisionRole);
            case "update" -> resolveUpdate(row, resolution);
            case "new_rule" -> resolveNew(row, resolution, decisionPoint, decisionRole, targetRuleId);
            case "add_basis" -> resolveBasis(row, resolution);
            case "coverage" -> resolveCoverage(row, resolution);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的待办");
        }
        row.setStatus("resolved");
        row.setResolution(resolution);
        row.setResolvedAt(LocalDateTime.now());
        reviews.updateById(row);
        eval.invalidate();
        return row;
    }

    private void resolveConflict(RuleReview row, String resolution, String decisionPoint, String decisionRole) {
        Rule left = must(row.getPublishedRuleId() != null ? row.getPublishedRuleId() : row.getDraftRuleId());
        Rule right = must(row.getOtherRuleId() != null ? row.getOtherRuleId() : row.getDraftRuleId());
        if ("pick_left".equals(resolution)) {
            publish(left, decisionPoint, decisionRole);
            retire(right);
            rememberReject(row, right);
        } else if ("pick_right".equals(resolution)) {
            publish(right, decisionPoint, decisionRole);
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
        published.setDsl(row.getProposedDsl());
        if (row.getProposedName() != null && !row.getProposedName().isBlank()) {
            published.setName(row.getProposedName());
        }
        if (row.getProposedSeverity() != null && !row.getProposedSeverity().isBlank()) {
            published.setSeverity(row.getProposedSeverity());
        }
        published.touch();
        rules.updateById(published);
        if (row.getCheckHint() != null && !row.getCheckHint().isBlank()) {
            // 例外核查提示随替换落库：决策视图命中行据此透出 checkHint
            sources.update(new LambdaUpdateWrapper<RuleSource>()
                    .eq(RuleSource::getRuleId, published.getId())
                    .set(RuleSource::getCheckHint, row.getCheckHint()));
        }
    }

    private void resolveNew(RuleReview row, String resolution, String decisionPoint, String decisionRole,
                            Long targetRuleId) {
        Rule draft = must(row.getDraftRuleId());
        if (!"draft".equals(draft.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "草稿已不在待审核状态，请刷新后重试");
        }
        if ("approve".equals(resolution)) {
            publish(draft, decisionPoint, decisionRole);
        } else if ("reject".equals(resolution)) {
            retire(draft);
        } else if ("merge_into".equals(resolution)) {
            Rule target = mustPublishedTarget(targetRuleId);
            RuleStrictness.Relation relation = RuleStrictness.compare(draft.getDsl(), draft.getSeverity(),
                    target.getDsl(), target.getSeverity());
            if (relation != RuleStrictness.Relation.EQUAL && relation != RuleStrictness.Relation.LOOSER) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "新规则比已发布规则更严或不可比较，不能直接并入，请选择发布为分支或替换现行");
            }
            absorbSources(draft, target, relation.name(), row);
            markMerged(draft, target.getId());
            closeRelatedPending(draft.getId(), "merge_into", row.getId());
        } else if ("replace_published".equals(resolution)) {
            Rule target = mustPublishedTarget(targetRuleId);
            target.setDsl(draft.getDsl());
            if (draft.getName() != null && !draft.getName().isBlank()) {
                target.setName(draft.getName());
            }
            if (draft.getSeverity() != null && !draft.getSeverity().isBlank()) {
                target.setSeverity(draft.getSeverity());
            }
            if (draft.getClauseRef() != null && !draft.getClauseRef().isBlank()) {
                target.setClauseRef(draft.getClauseRef());
            }
            target.touch();
            rules.updateById(target);
            absorbSources(draft, target, "STRICTER", row);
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
            RuleStrictness.Relation relation = RuleStrictness.compare(draft.getDsl(), draft.getSeverity(),
                    keeper.getDsl(), keeper.getSeverity());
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

    private void resolveBasis(RuleReview row, String resolution) {
        if ("skip_basis".equals(resolution)) {
            return;
        }
        if (!"add_basis".equals(resolution)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请补上依据或不补");
        }
        Long ruleId = row.getPublishedRuleId() != null ? row.getPublishedRuleId() : row.getDraftRuleId();
        if (ruleId == null || row.getItemId() == null) {
            return;
        }
        Long exists = bases.selectCount(new LambdaQueryWrapper<RuleBasis>()
                .eq(RuleBasis::getRuleId, ruleId)
                .eq(RuleBasis::getItemId, row.getItemId()));
        if (exists == null || exists <= 0) {
            RuleBasis basis = new RuleBasis();
            basis.setRuleId(ruleId);
            basis.setPolicyId(row.getPolicyId());
            basis.setClauseId(row.getClauseId());
            basis.setItemId(row.getItemId());
            basis.setClauseNo(row.getClauseNo());
            basis.setCreatedAt(LocalDateTime.now());
            bases.insert(basis);
        }
        // 记为补充依据后，来源草稿不再保留为独立草稿，统一归入目标规则的纳入依据
        Long draftId = row.getDraftRuleId();
        if (draftId != null && !draftId.equals(ruleId)) {
            Rule draft = rules.selectById(draftId);
            Rule target = rules.selectById(ruleId);
            if (draft != null && target != null && "draft".equals(draft.getStatus())) {
                absorbSources(draft, target, "EQUAL", row);
                markMerged(draft, target.getId());
                closeRelatedPending(draft.getId(), "add_basis", row.getId());
            }
        }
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

    private void resolveCoverage(RuleReview row, String resolution) {
        if ("keep_both".equals(resolution)) {
            return;
        }
        if (!"keep_wider".equals(resolution)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择两条都留，或只留更宽的一条");
        }
        retire(must(row.getOtherRuleId()));
    }

    private void rememberReject(RuleReview row, Rule loser) {
        String canon = RuleCanonical.of(loser.getDsl());
        String fingerprint = RuleCanonical.fingerprint("reject",
                loser.getLeaseSegment() == null ? "" : loser.getLeaseSegment(),
                canon, loser.getSeverity() == null ? "" : loser.getSeverity());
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

    /** 发布动作：受目录约束的场景（lease）必须先归点，判定点必须在目录内。 */
    private void publish(Rule rule, String decisionPoint, String decisionRole) {
        if (catalog.covers(rule.getScenario())) {
            rule.setDecisionPoint(catalog.requireKnownPoint(decisionPoint));
            rule.setDecisionRole(catalog.normalizeRole(decisionRole));
        }
        rule.setStatus("published");
        rule.setEnabled(true);
        rule.touch();
        rules.updateById(rule);
        // 草稿发布后回填仍指向它的补充依据待办，避免卡片左侧仍显示“还没有已发布规则”
        reviews.update(null, new LambdaUpdateWrapper<RuleReview>()
                .eq(RuleReview::getDecisionType, "add_basis")
                .eq(RuleReview::getStatus, "pending")
                .eq(RuleReview::getDraftRuleId, rule.getId())
                .set(RuleReview::getPublishedRuleId, rule.getId()));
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
        item.put("severity", rule.getSeverity());
        item.put("status", rule.getStatus());
        item.put("dsl", rule.getDsl());
        item.put("clauseRef", rule.getClauseRef());
        item.put("itemId", rule.getItemId());
        return item;
    }
}
