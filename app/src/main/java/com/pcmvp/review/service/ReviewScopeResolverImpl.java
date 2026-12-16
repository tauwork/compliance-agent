package com.pcmvp.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.audit.review.ReviewScope;
import com.pcmvp.audit.review.ReviewScopeResolver;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.domain.ReviewScenario;
import com.pcmvp.review.domain.ReviewScenarioDocumentLibrary;
import com.pcmvp.review.domain.ReviewScenarioLibrary;
import com.pcmvp.review.domain.ReviewScenarioRuleSet;
import com.pcmvp.review.mapper.DocumentLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioDocumentLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioLibraryMapper;
import com.pcmvp.review.mapper.ReviewScenarioMapper;
import com.pcmvp.review.mapper.ReviewScenarioRuleSetMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/** 预审按业务类型找到勾选了对应单据库的审核场景，合并其规则集和知识库。 */
@Service
public class ReviewScopeResolverImpl implements ReviewScopeResolver {

    private final DocumentLibraryMapper documentLibraries;
    private final ReviewScenarioMapper scenarios;
    private final ReviewScenarioDocumentLibraryMapper documentLinks;
    private final ReviewScenarioRuleSetMapper ruleLinks;
    private final ReviewScenarioLibraryMapper knowledgeLinks;

    public ReviewScopeResolverImpl(DocumentLibraryMapper documentLibraries, ReviewScenarioMapper scenarios,
                                   ReviewScenarioDocumentLibraryMapper documentLinks,
                                   ReviewScenarioRuleSetMapper ruleLinks,
                                   ReviewScenarioLibraryMapper knowledgeLinks) {
        this.documentLibraries = documentLibraries;
        this.scenarios = scenarios;
        this.documentLinks = documentLinks;
        this.ruleLinks = ruleLinks;
        this.knowledgeLinks = knowledgeLinks;
    }

    @Override
    public ReviewScope resolve(String businessScenario, String leaseSegment) {
        List<Long> libraryIds = documentLibraries.selectList(new LambdaQueryWrapper<DocumentLibrary>()
                        .eq(DocumentLibrary::getScenario, businessScenario))
                .stream().map(DocumentLibrary::getId).toList();
        List<ReviewScope> matched = new ArrayList<>();
        for (ReviewScenario scenario : scenarios.selectList(new LambdaQueryWrapper<ReviewScenario>()
                .orderByAsc(ReviewScenario::getId))) {
            // 只匹配同条线的场景：政府单据不能命中集体场景，反之亦然
            if (!sameSegment(scenario.getLeaseSegment(), leaseSegment)) continue;
            List<Long> docs = documentLinks.selectList(new LambdaQueryWrapper<ReviewScenarioDocumentLibrary>()
                            .eq(ReviewScenarioDocumentLibrary::getScenarioId, scenario.getId()))
                    .stream().map(ReviewScenarioDocumentLibrary::getLibraryId).toList();
            boolean hit = !docs.isEmpty() && docs.stream().anyMatch(libraryIds::contains);
            if (!hit) continue;
            matched.add(scopeOf(scenario));
        }
        if (matched.isEmpty()) {
            return ReviewScope.legacy(businessScenario);
        }
        return ReviewScope.merge(businessScenario, matched);
    }

    private static boolean sameSegment(String scenarioSegment, String leaseSegment) {
        String left = scenarioSegment == null ? "" : scenarioSegment.trim();
        String right = leaseSegment == null ? "" : leaseSegment.trim();
        return left.equals(right);
    }

    private ReviewScope scopeOf(ReviewScenario scenario) {
        List<Long> sets = ruleLinks.selectList(new LambdaQueryWrapper<ReviewScenarioRuleSet>()
                        .eq(ReviewScenarioRuleSet::getScenarioId, scenario.getId()))
                .stream().map(ReviewScenarioRuleSet::getSetId).toList();
        List<Long> libraries = knowledgeLinks.selectList(new LambdaQueryWrapper<ReviewScenarioLibrary>()
                        .eq(ReviewScenarioLibrary::getScenarioId, scenario.getId()))
                .stream().map(ReviewScenarioLibrary::getLibraryId).toList();
        return new ReviewScope(null, scenario.getName(), sets, new java.util.LinkedHashSet<>(libraries));
    }
}
