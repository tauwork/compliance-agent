package com.pcmvp.agent.service;

import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.service.RuleCanonical;
import com.pcmvp.rule.service.RuleReviewPolicy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * 一次拆解相对已发布规则的差异。相同标准不产生新草稿；需要人决定的才进入审核待办。
 * scopeLabel 返回 null 表示两份文件不会在同一次预审里碰到。
 */
public final class RuleAdmission {

    private RuleAdmission() {
    }

    public record Decision(
            String type,
            String fingerprint,
            String scopeLabel,
            Rule left,
            Rule right,
            Long itemId,
            String clauseNo,
            String itemText,
            String proposedDsl,
            String proposedName,
            Boolean proposedReviewRequired,
            String detail,
            /** update 待办携带的人工核查提示（例外关联改写产出），replace 时落到 rule_source.check_hint。 */
            String proposedCheckHint
    ) {
    }

    public record Result(List<Rule> toInsert, List<Decision> decisions) {
    }

    public static Result classify(long policyId, String leaseSegment, List<Rule> incoming, List<Rule> published,
                                  Set<String> resolved, Set<String> existingSources,
                                  Map<Long, Long> clausePolicy,
                                  BiFunction<Long, Long, String> scopeLabel) {
        Map<String, Rule> publishedByKey = new LinkedHashMap<>();
        Map<String, List<Rule>> publishedByCanon = new LinkedHashMap<>();
        Map<Long, Rule> publishedByItem = new LinkedHashMap<>();
        for (Rule rule : published) {
            if (!Boolean.TRUE.equals(rule.getEnabled()) || !"published".equals(rule.getStatus())) {
                continue;
            }
            String canon = RuleCanonical.of(rule.getDsl());
            publishedByKey.putIfAbsent(key(canon, reviewToken(rule)), rule);
            publishedByCanon.computeIfAbsent(canon, k -> new ArrayList<>()).add(rule);
            if (rule.getItemId() != null) {
                publishedByItem.putIfAbsent(rule.getItemId(), rule);
            }
        }

        List<Rule> toInsert = new ArrayList<>();
        List<Decision> decisions = new ArrayList<>();
        Map<String, Rule> admitted = new LinkedHashMap<>();
        Set<String> seen = new java.util.HashSet<>();

        for (Rule draft : incoming) {
            draft.setEnabled(false);
            String canon = RuleCanonical.of(draft.getDsl());
            String token = reviewToken(draft);
            if (resolved.contains(fingerprint(leaseSegment, "reject", canon, token))) {
                continue;
            }
            String key = key(canon, token);
            Long draftPolicy = policyOf(draft, policyId, clausePolicy, true);
            Rule same = publishedByKey.get(key);
            if (same != null && label(scopeLabel, policyOf(same, policyId, clausePolicy, false), draftPolicy) != null) {
                // 同一标准：同一条款项、或该(政策, 条款)已是该规则来源时静默跳过；
                // 其余来源落草稿进入待合并，由合并顾问指向同条已发布规则。
                if (draft.getItemId() == null || draft.getItemId().equals(same.getItemId())
                        || isExistingSource(existingSources, same, draftPolicy, draft)) {
                    continue;
                }
            }
            Rule onItem = draft.getItemId() == null ? null : publishedByItem.get(draft.getItemId());
            if (onItem != null && !canon.equals(RuleCanonical.of(onItem.getDsl()))) {
                add(decisions, seen, resolved, update(leaseSegment, onItem, draft, label(scopeLabel,
                        policyOf(onItem, policyId, clausePolicy, false), draftPolicy)));
                continue;
            }
            Rule publishedConflict = conflictWith(publishedByCanon.get(canon), draft, policyId, clausePolicy, scopeLabel);
            if (publishedConflict != null) {
                if (admitted.containsKey(key)) {
                    continue;
                }
                admit(draft, key, toInsert, admitted);
                add(decisions, seen, resolved, conflict(leaseSegment, publishedConflict, draft, label(scopeLabel,
                        policyOf(publishedConflict, policyId, clausePolicy, false), draftPolicy)));
                continue;
            }
            if (draft.getItemId() == null && admitted.containsKey(key)) {
                continue;
            }
            Rule otherNew = otherSeverity(admitted, canon, key);
            admit(draft, key, toInsert, admitted);
            if (otherNew != null) {
                add(decisions, seen, resolved, conflict(leaseSegment, otherNew, draft, label(scopeLabel,
                        policyOf(otherNew, policyId, clausePolicy, false), draftPolicy)));
            } else {
                add(decisions, seen, resolved, fresh(leaseSegment, draft, label(scopeLabel, draftPolicy, draftPolicy)));
            }
        }

        List<Rule> pool = new ArrayList<>();
        for (Rule rule : published) {
            if (Boolean.TRUE.equals(rule.getEnabled()) && "published".equals(rule.getStatus())) {
                pool.add(rule);
            }
        }
        pool.addAll(toInsert);
        Set<Rule> incomingRules = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        incomingRules.addAll(toInsert);
        for (int i = 0; i < pool.size(); i++) {
            for (int j = i + 1; j < pool.size(); j++) {
                Rule a = pool.get(i);
                Rule b = pool.get(j);
                // 只检查本轮新拆出的规则与既有规则的覆盖关系，避免重拆时把历史已发布规则之间的旧关系重复记到当前政策
                if (!incomingRules.contains(a) && !incomingRules.contains(b)) {
                    continue;
                }
                if (!reviewToken(a).equals(reviewToken(b))) {
                    continue;
                }
                String scope = label(scopeLabel, policyOf(a, policyId, clausePolicy, false),
                        policyOf(b, policyId, clausePolicy, false));
                if (scope == null) {
                    continue;
                }
                if (RuleCanonical.narrower(a.getDsl(), b.getDsl())) {
                    add(decisions, seen, resolved, coverage(leaseSegment, b, a, scope));
                } else if (RuleCanonical.narrower(b.getDsl(), a.getDsl())) {
                    add(decisions, seen, resolved, coverage(leaseSegment, a, b, scope));
                }
            }
        }
        return new Result(List.copyOf(toInsert), List.copyOf(decisions));
    }

    private static void admit(Rule draft, String key, List<Rule> toInsert, Map<String, Rule> admitted) {
        toInsert.add(draft);
        admitted.putIfAbsent(key, draft);
    }

    /** 该规则的来源集合里是否已有这条(政策, 条款)。 */
    private static boolean isExistingSource(Set<String> existingSources, Rule published,
                                            Long policyId, Rule draft) {
        if (existingSources == null || existingSources.isEmpty()
                || published.getId() == null || draft.getClauseId() == null) {
            return false;
        }
        return existingSources.contains(sourceKey(published.getId(), policyId, draft.getClauseId()));
    }

    public static String sourceKey(Long ruleId, Long policyId, Long clauseId) {
        return ruleId + "|" + policyId + "|" + clauseId;
    }

    private static Rule conflictWith(List<Rule> sameCanon, Rule draft, long policyId, Map<Long, Long> clausePolicy,
                                     BiFunction<Long, Long, String> scopeLabel) {
        if (sameCanon == null) {
            return null;
        }
        for (Rule rule : sameCanon) {
            if (reviewToken(rule).equals(reviewToken(draft))) {
                continue;
            }
            if (label(scopeLabel, policyOf(rule, policyId, clausePolicy, false),
                    policyOf(draft, policyId, clausePolicy, true)) != null) {
                return rule;
            }
        }
        return null;
    }

    private static Rule otherSeverity(Map<String, Rule> admitted, String canon, String key) {
        for (Map.Entry<String, Rule> entry : admitted.entrySet()) {
            if (entry.getKey().startsWith(canon + "\u0000") && !entry.getKey().equals(key)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void add(List<Decision> decisions, Set<String> seen, Set<String> resolved, Decision decision) {
        if (decision == null || resolved.contains(decision.fingerprint()) || !seen.add(decision.fingerprint())) {
            return;
        }
        decisions.add(decision);
    }

    private static Decision update(String leaseSegment, Rule published, Rule draft, String scope) {
        return new Decision("update", fingerprint(leaseSegment, "update", String.valueOf(published.getId()),
                RuleCanonical.of(draft.getDsl())),
                scope, published, null, draft.getItemId(), draft.getClauseRef(), draft.getEvidenceQuote(),
                draft.getDsl(), draft.getName(), draft.getReviewRequired(),
                "「" + published.getName() + "」的判断标准有变化",
                checkHintOf(draft, RuleReviewPolicy.requiresReview(draft.getReviewRequired())));
    }

    private static Decision conflict(String leaseSegment, Rule left, Rule right, String scope) {
        // fingerprint 含双方条款项 ID：跨政策对同一已发布规则的同类冲突各自成待办，
        // 否则先入库的政策会占用全局指纹，后入库政策的冲突决策被 replacePending
        // 按 fingerprint 跳过，草稿已插入却没有待办（孤儿草稿，D-8-16 即此情形）。
        return new Decision("conflict", fingerprint(leaseSegment, "conflict", RuleCanonical.of(left.getDsl()),
                reviewToken(left), reviewToken(right),
                String.valueOf(left.getItemId()), String.valueOf(right.getItemId())),
                scope, left, right, right.getItemId(), right.getClauseRef(), right.getEvidenceQuote(),
                null, null, null,
                "条件相同，命中后处置不同（确定违规 / 需人工复核）", null);
    }

    private static Decision fresh(String leaseSegment, Rule draft, String scope) {
        return new Decision("new_rule", fingerprint(leaseSegment, "new", String.valueOf(draft.getItemId()),
                RuleCanonical.of(draft.getDsl())),
                scope, null, draft, draft.getItemId(), draft.getClauseRef(), draft.getEvidenceQuote(),
                draft.getDsl(), draft.getName(), draft.getReviewRequired(),
                "新规则：" + draft.getName(),
                checkHintOf(draft, RuleReviewPolicy.requiresReview(draft.getReviewRequired())));
    }

    /** 需人工复核的草稿必须携带人工核查提示；草稿侧缺失时给可执行的默认提示，确定违规强制清空。 */
    private static String checkHintOf(Rule draft, boolean reviewRequired) {
        if (!reviewRequired) return null;
        String hint = draft.getCheckHint();
        if (hint != null && !hint.isBlank()) return hint.trim();
        String name = draft.getName() == null || draft.getName().isBlank() ? "该规则" : draft.getName();
        return "命中本规则时需人工复核：请核实单据是否实际违反「" + name + "」";
    }

    private static Decision coverage(String leaseSegment, Rule wider, Rule narrower, String scope) {
        return new Decision("coverage", fingerprint(leaseSegment, "coverage", RuleCanonical.of(wider.getDsl()),
                RuleCanonical.of(narrower.getDsl()), String.valueOf(wider.getItemId()), String.valueOf(narrower.getItemId())),
                scope, wider, narrower, narrower.getItemId(), narrower.getClauseRef(), narrower.getEvidenceQuote(),
                null, null, null,
                "「" + narrower.getName() + "」的条件完全落在「" + wider.getName() + "」里，命中后处置相同", null);
    }

    /** 条线是指纹的第一段：另一条线的同指纹待办互不相干，非租赁传空串。 */
    private static String fingerprint(String leaseSegment, String type, String... parts) {
        String[] all = new String[parts.length + 1];
        all[0] = leaseSegment == null ? "" : leaseSegment;
        System.arraycopy(parts, 0, all, 1, parts.length);
        return RuleCanonical.fingerprint(type, all);
    }

    private static String label(BiFunction<Long, Long, String> scopeLabel, Long left, Long right) {
        if (left == null || right == null) {
            return null;
        }
        return scopeLabel.apply(left, right);
    }

    private static Long policyOf(Rule rule, long current, Map<Long, Long> clausePolicy, boolean incoming) {
        if (incoming) {
            return current;
        }
        if (rule.getClauseId() == null) {
            return null;
        }
        return clausePolicy.get(rule.getClauseId());
    }

    private static String key(String canon, String token) {
        return canon + "\u0000" + token;
    }

    /** 指纹与去重键沿用存量“红/黄”token，不对外展示。 */
    private static String reviewToken(Rule rule) {
        return RuleReviewPolicy.legacyFingerprintToken(rule.getReviewRequired());
    }

}
