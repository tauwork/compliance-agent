package com.pcmvp.policy.structure.semantic.persist;

import com.pcmvp.policy.structure.parser.ShadowParseResult;
import com.pcmvp.policy.structure.parser.ShadowParseService;
import com.pcmvp.policy.structure.parser.persist.ShadowPersistService;
import com.pcmvp.policy.structure.semantic.LeaseSemanticAnalyzer;
import com.pcmvp.policy.structure.semantic.NormRecord;
import com.pcmvp.policy.structure.semantic.RoleAssignment;
import com.pcmvp.policy.structure.semantic.SemanticResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 把角色和 norm 落到 shadow 表。
 * 不写 clause_item，不调用 ClauseItemService。
 */
@Service
public class SemanticPersistService {

    private final ShadowParseService parseService;
    private final ShadowPersistService shadowPersist;
    private final LeaseSemanticAnalyzer analyzer;
    private final DocumentRoleShadowMapper roleMapper;
    private final DocumentNormShadowMapper normMapper;

    public SemanticPersistService(ShadowParseService parseService,
                                  ShadowPersistService shadowPersist,
                                  LeaseSemanticAnalyzer analyzer,
                                  DocumentRoleShadowMapper roleMapper,
                                  DocumentNormShadowMapper normMapper) {
        this.parseService = parseService;
        this.shadowPersist = shadowPersist;
        this.analyzer = analyzer;
        this.roleMapper = roleMapper;
        this.normMapper = normMapper;
    }

    public SemanticResult analyze(Long policyId, String profile) {
        ShadowParseResult parsed = parseService.parsePolicy(policyId, profile);
        return analyzer.analyze(parsed.nodes());
    }

    @Transactional
    public Summary persist(Long policyId, String profile) {
        ShadowPersistService.PersistSummary run = shadowPersist.persist(policyId, profile);
        SemanticResult result = analyze(policyId, profile);
        for (RoleAssignment role : result.roles()) {
            DocumentRoleShadow row = new DocumentRoleShadow();
            row.setRunId(run.runId());
            row.setPolicyId(policyId);
            row.setNodeKey(role.nodeKey());
            row.setRole(role.role());
            row.setRoleReason(role.reason());
            row.setInherited(role.inherited());
            row.setNormExpected(role.normExpected());
            roleMapper.insert(row);
        }
        for (NormRecord norm : result.norms()) {
            DocumentNormShadow row = new DocumentNormShadow();
            row.setRunId(run.runId());
            row.setPolicyId(policyId);
            row.setClauseId(norm.clauseId());
            row.setNodeKey(norm.nodeKey());
            row.setNormKey(norm.normKey());
            row.setSeq(norm.seq());
            row.setModality(norm.modality());
            row.setSubject(norm.subject());
            row.setAction(norm.action());
            row.setObjectText(norm.objectText());
            row.setConditionText(norm.condition());
            row.setExceptionText(norm.exceptionText());
            row.setThresholdText(norm.threshold());
            row.setEvidenceText(norm.evidenceText());
            row.setEvidenceCharStart(norm.evidenceCharStart());
            row.setEvidenceCharEnd(norm.evidenceCharEnd());
            normMapper.insert(row);
        }
        return new Summary(run.runId(), policyId, result.roles().size(), result.norms().size(),
                result.rules().size());
    }

    public record Summary(long runId, long policyId, int roles, int norms, int ruleCandidates) {
    }
}
