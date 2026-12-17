package com.pcmvp.policy.structure.semantic;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.mapper.ClauseItemMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleVersion;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleVersionMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 把已发布规则的证据改挂到当前 active 条款项，并补一行 rule_version。
 *
 * <p>不改 DSL，不启用草稿。只有显式调用才会写库。
 */
@Service
public class LeaseRuleRelease {

    private final RuleMapper ruleMapper;
    private final RuleVersionMapper versionMapper;
    private final ClauseItemMapper itemMapper;

    public LeaseRuleRelease(RuleMapper ruleMapper, RuleVersionMapper versionMapper, ClauseItemMapper itemMapper) {
        this.ruleMapper = ruleMapper;
        this.versionMapper = versionMapper;
        this.itemMapper = itemMapper;
    }

    @Transactional
    public ReleaseSummary releasePublished(String scenario) {
        String use = scenario == null || scenario.isBlank() ? "lease" : scenario;
        List<Rule> rules = ruleMapper.selectList(new LambdaQueryWrapper<Rule>()
                .eq(Rule::getScenario, use)
                .eq(Rule::getStatus, "published")
                .eq(Rule::getEnabled, true));
        int rebound = 0;
        int versions = 0;
        LocalDateTime now = LocalDateTime.now();
        for (Rule rule : rules) {
            if (rebind(rule)) {
                rebound++;
            }
            if (ensureVersion(rule, now)) {
                versions++;
            }
        }
        return new ReleaseSummary(use, rules.size(), rebound, versions);
    }

    private boolean rebind(Rule rule) {
        if (rule.getItemId() == null) {
            return false;
        }
        ClauseItem current = itemMapper.selectById(rule.getItemId());
        if (current == null || "active".equals(current.getStatus())) {
            return false;
        }
        List<ClauseItem> active = itemMapper.selectList(new LambdaQueryWrapper<ClauseItem>()
                .eq(ClauseItem::getClauseId, current.getClauseId())
                .eq(ClauseItem::getStatus, "active"));
        Long next = chooseItem(current.getItemText(), active);
        if (next == null || next.equals(rule.getItemId())) {
            return false;
        }
        rule.setItemId(next);
        rule.setUpdatedAt(LocalDateTime.now());
        ruleMapper.updateById(rule);
        return true;
    }

    private boolean ensureVersion(Rule rule, LocalDateTime now) {
        Long count = versionMapper.selectCount(new LambdaQueryWrapper<RuleVersion>()
                .eq(RuleVersion::getRuleId, rule.getId()));
        if (count != null && count > 0) {
            return false;
        }
        RuleVersion version = new RuleVersion();
        version.setRuleId(rule.getId());
        version.setVersionNo(1);
        version.setDsl(rule.getDsl());
        version.setReviewRequired(rule.getReviewRequired());
        version.setEffectiveFrom(now);
        version.setStatus("active");
        version.setCreatedAt(now);
        versionMapper.insert(version);
        return true;
    }

    /** 旧条款项对上新切分里文本重合最长的 active 项。对不上且同条不止一项时不猜。 */
    public static Long chooseItem(String oldText, List<ClauseItem> active) {
        if (active == null || active.isEmpty()) {
            return null;
        }
        String needle = compact(oldText);
        ClauseItem best = null;
        int bestScore = 0;
        for (ClauseItem item : active) {
            String hay = compact(item.getItemText());
            int score = 0;
            if (!needle.isEmpty() && hay.equals(needle)) {
                score = 10_000 + hay.length();
            } else if (!needle.isEmpty() && (hay.contains(needle) || needle.contains(hay))) {
                score = Math.min(hay.length(), needle.length());
            }
            if (score > bestScore) {
                bestScore = score;
                best = item;
            }
        }
        if (best != null) {
            return best.getId();
        }
        return active.size() == 1 ? active.get(0).getId() : null;
    }

    private static String compact(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }

    public record ReleaseSummary(String scenario, int published, int rebound, int versions) {
    }
}
