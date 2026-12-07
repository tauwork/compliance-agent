package com.pcmvp.audit.review;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 一次审核要用的范围。规则集为空表示沿用该业务类型下全部已发布规则。
 * 知识库为空表示条款原文不按库过滤。
 */
public record ReviewScope(
        String businessScenario,
        String scenarioName,
        List<Long> ruleSetIds,
        Set<Long> knowledgeLibraryIds) {

    public ReviewScope {
        ruleSetIds = ruleSetIds == null ? List.of() : List.copyOf(ruleSetIds);
        knowledgeLibraryIds = knowledgeLibraryIds == null ? Set.of() : Set.copyOf(knowledgeLibraryIds);
    }

    public static ReviewScope legacy(String businessScenario) {
        return new ReviewScope(businessScenario, null, List.of(), Set.of());
    }

    public boolean usesRuleSets() {
        return !ruleSetIds.isEmpty();
    }

    public static ReviewScope merge(String businessScenario, Collection<ReviewScope> parts) {
        LinkedHashSet<Long> sets = new LinkedHashSet<>();
        LinkedHashSet<Long> libraries = new LinkedHashSet<>();
        String name = null;
        for (ReviewScope part : parts) {
            sets.addAll(part.ruleSetIds);
            libraries.addAll(part.knowledgeLibraryIds);
            if (name == null) name = part.scenarioName;
        }
        return new ReviewScope(businessScenario, name, List.copyOf(sets), libraries);
    }
}
