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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    public RuleReviewService(RuleReviewMapper reviews, RuleBasisMapper bases, RuleMapper rules,
                             RuleSourceMapper sources, DroolsEvalService eval, DecisionViewCatalog catalog) {
        this.reviews = reviews;
        this.bases = bases;
        this.rules = rules;
        this.sources = sources;
        this.eval = eval;
        this.catalog = catalog;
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
        return out;
    }

    /** resolution 触发发布时，受目录约束的场景必须带判定点（decisionPoint），角色选填。 */
    @Transactional
    public RuleReview resolve(Long id, String resolution, String decisionPoint, String decisionRole) {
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
            case "new_rule" -> resolveNew(row, resolution, decisionPoint, decisionRole);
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

    private void resolveNew(RuleReview row, String resolution, String decisionPoint, String decisionRole) {
        Rule draft = must(row.getDraftRuleId());
        if ("approve".equals(resolution)) {
            publish(draft, decisionPoint, decisionRole);
        } else if ("reject".equals(resolution)) {
            retire(draft);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请通过或驳回");
        }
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
        if (exists != null && exists > 0) {
            return;
        }
        RuleBasis basis = new RuleBasis();
        basis.setRuleId(ruleId);
        basis.setPolicyId(row.getPolicyId());
        basis.setClauseId(row.getClauseId());
        basis.setItemId(row.getItemId());
        basis.setClauseNo(row.getClauseNo());
        basis.setCreatedAt(LocalDateTime.now());
        bases.insert(basis);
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
