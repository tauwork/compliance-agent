package com.pcmvp.policy.structure.parser.persist;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.structure.parser.DocumentEdge;
import com.pcmvp.policy.structure.parser.DocumentNode;
import com.pcmvp.policy.structure.parser.ShadowParseResult;
import com.pcmvp.policy.structure.parser.ShadowParseService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Phase 1 shadow 落库。
 *
 * <p>只写 {@code document_parse_run / document_node_shadow / document_edge_shadow}；
 * 不写 {@code clause_item}，不触发生产重建。
 */
@Service
public class ShadowPersistService {

    private final ShadowParseService parseService;
    private final DocumentParseRunMapper runMapper;
    private final DocumentNodeShadowMapper nodeMapper;
    private final DocumentEdgeShadowMapper edgeMapper;

    public ShadowPersistService(ShadowParseService parseService,
                                DocumentParseRunMapper runMapper,
                                DocumentNodeShadowMapper nodeMapper,
                                DocumentEdgeShadowMapper edgeMapper) {
        this.parseService = parseService;
        this.runMapper = runMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
    }

    @Transactional
    public PersistSummary persist(Long policyId, String profileCode) {
        ShadowParseResult result = parseService.parsePolicy(policyId, profileCode);

        DocumentParseRun run = new DocumentParseRun();
        run.setPolicyId(policyId);
        run.setParserVersion(result.diagnostics().parserVersion());
        run.setProfileCode(result.diagnostics().profileCode());
        run.setClauseCount(result.diagnostics().clauseCount());
        run.setNodeCount(result.diagnostics().nodeCount());
        run.setEdgeCount(result.diagnostics().edgeCount());
        run.setFragmentNodes(result.diagnostics().fragmentNodes());
        run.setEmptyNodes(result.diagnostics().emptyNodes());
        run.setNumberingErrors(result.diagnostics().numberingErrors());
        runMapper.insert(run);

        int nodes = 0;
        int edges = 0;
        for (DocumentNode n : result.nodes()) {
            DocumentNodeShadow row = new DocumentNodeShadow();
            row.setRunId(run.getId());
            row.setPolicyId(n.policyId());
            row.setClauseId(n.clauseId());
            row.setClauseKey(n.clauseKey());
            row.setNodeKey(n.nodeKey());
            row.setParentKey(n.parentKey());
            row.setNodeType(n.nodeType());
            row.setLevel(n.level());
            row.setMarker(n.marker());
            row.setMarkerSeq(n.markerSeq());
            row.setSeq(n.seq());
            row.setCharStart(n.charStart());
            row.setCharEnd(n.charEnd());
            row.setText(n.text());
            nodeMapper.insert(row);
            nodes++;

            if (n.edges() == null) {
                continue;
            }
            for (DocumentEdge e : n.edges()) {
                DocumentEdgeShadow edge = new DocumentEdgeShadow();
                edge.setRunId(run.getId());
                edge.setPolicyId(n.policyId());
                edge.setClauseId(n.clauseId());
                edge.setFromNodeKey(n.nodeKey());
                edge.setEdgeType(e.edgeType());
                edge.setTargetText(e.targetText());
                edge.setFromCharStart(e.fromCharStart());
                edge.setFromCharEnd(e.fromCharEnd());
                edge.setToNodeKey(e.toNodeKey());
                edge.setStatus(e.status());
                edgeMapper.insert(edge);
                edges++;
            }
        }

        return new PersistSummary(run.getId(), policyId, run.getProfileCode(),
                run.getParserVersion(), run.getClauseCount(), nodes, edges);
    }

    public PersistedView latest(Long policyId) {
        DocumentParseRun run = runMapper.selectOne(new LambdaQueryWrapper<DocumentParseRun>()
                .eq(DocumentParseRun::getPolicyId, policyId)
                .orderByDesc(DocumentParseRun::getId)
                .last("limit 1"));
        if (run == null) {
            return null;
        }
        List<DocumentNodeShadow> nodes = nodeMapper.selectList(
                new LambdaQueryWrapper<DocumentNodeShadow>()
                        .eq(DocumentNodeShadow::getRunId, run.getId())
                        .orderByAsc(DocumentNodeShadow::getClauseId)
                        .orderByAsc(DocumentNodeShadow::getSeq));
        List<DocumentEdgeShadow> edges = edgeMapper.selectList(
                new LambdaQueryWrapper<DocumentEdgeShadow>()
                        .eq(DocumentEdgeShadow::getRunId, run.getId())
                        .orderByAsc(DocumentEdgeShadow::getClauseId)
                        .orderByAsc(DocumentEdgeShadow::getId));
        return new PersistedView(run, nodes, edges);
    }

    public record PersistSummary(
            Long runId,
            Long policyId,
            String profileCode,
            String parserVersion,
            Integer clauseCount,
            Integer nodeCount,
            Integer edgeCount
    ) {
    }

    public record PersistedView(
            DocumentParseRun run,
            List<DocumentNodeShadow> nodes,
            List<DocumentEdgeShadow> edges
    ) {
    }
}
