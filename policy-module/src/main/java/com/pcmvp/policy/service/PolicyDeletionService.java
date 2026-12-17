package com.pcmvp.policy.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.policy.audit.PolicyAudit;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicySourceFile;
import com.pcmvp.policy.ingest.SourceFileStorage;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.mapper.PolicySourceFileMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 政策物理删除。
 * <p>政策是知识库、规则和审计追溯的源头，删除前先检查它是否还被「已发布且启用」的规则使用；
 * 有则拒绝，要求先停用规则。删除会清理政策派生出来的条款、义务、分片、向量、问答、原文件
 * 以及由它拆出的规则；历史预审/审核记录保持原样，不做改写。
 */
@Service
public class PolicyDeletionService {

    private static final Logger log = LoggerFactory.getLogger(PolicyDeletionService.class);

    private final PolicyMapper policyMapper;
    private final PolicySourceFileMapper sourceFileMapper;
    private final JdbcTemplate jdbc;
    private final SourceFileStorage storage;
    private final ObjectProvider<PolicyAudit> auditProvider;

    public PolicyDeletionService(PolicyMapper policyMapper, PolicySourceFileMapper sourceFileMapper,
                                 JdbcTemplate jdbc, SourceFileStorage storage,
                                 ObjectProvider<PolicyAudit> auditProvider) {
        this.policyMapper = policyMapper;
        this.sourceFileMapper = sourceFileMapper;
        this.jdbc = jdbc;
        this.storage = storage;
        this.auditProvider = auditProvider;
    }

    /** 删除政策及其全部派生数据；返回各表清理数量，供前端提示。 */
    @Transactional
    public Map<String, Object> delete(Long policyId, Long actorId) {
        Policy policy = policyMapper.selectById(policyId);
        if (policy == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        }

        String codePrefix = "D-" + policyId + "-";
        String codePattern = codePrefix + "%";
        List<String> publishedRules = jdbc.queryForList("""
                SELECT r.code
                FROM rule r
                WHERE r.status = 'published' AND r.enabled = TRUE
                  AND (r.clause_id IN (SELECT id FROM clause WHERE policy_id = ?)
                       OR r.code LIKE ?)
                ORDER BY r.code
                """, String.class, policyId, codePattern);
        if (!publishedRules.isEmpty()) {
            String codes = String.join("、", publishedRules.subList(0, Math.min(10, publishedRules.size())));
            String more = publishedRules.size() > 10 ? "等" : "";
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该政策有 " + publishedRules.size() + " 条已发布且启用的规则（" + codes + more
                            + "），请先在规则库停用后再删除");
        }

        long clauses = count("SELECT count(*) FROM clause WHERE policy_id = ?", policyId);
        long chunks = count("SELECT count(*) FROM policy_chunk WHERE policy_id = ?", policyId);
        long qas = count("SELECT count(*) FROM policy_qa WHERE policy_id = ?", policyId);
        long rules = count("""
                SELECT count(*) FROM rule r
                WHERE r.clause_id IN (SELECT id FROM clause WHERE policy_id = ?)
                   OR r.code LIKE ?
                """, policyId, codePattern);
        List<PolicySourceFile> files = sourceFiles(policy);

        // 先清引用本政策规则/条款的待办，避免规则删除后 rule_review 悬空
        jdbc.update("""
                DELETE FROM rule_review rv
                WHERE rv.policy_id = ?
                   OR rv.clause_id IN (SELECT c.id FROM clause c WHERE c.policy_id = ?)
                   OR EXISTS (
                       SELECT 1 FROM rule r
                       WHERE r.id IN (rv.published_rule_id, rv.draft_rule_id, rv.other_rule_id)
                         AND (r.clause_id IN (SELECT c2.id FROM clause c2 WHERE c2.policy_id = ?)
                              OR r.code LIKE ?)
                   )
                """, policyId, policyId, policyId, codePattern);

        // 先删规则与审核场景绑定，再删条款；否则 clause 被删后规则会失去定位依据
        jdbc.update("""
                DELETE FROM review_scenario_rule rsr
                USING rule r
                WHERE rsr.rule_id = r.id
                  AND (r.clause_id IN (SELECT id FROM clause WHERE policy_id = ?)
                       OR r.code LIKE ?)
                """, policyId, codePattern);
        jdbc.update("DELETE FROM rule r USING clause c WHERE r.clause_id = c.id AND c.policy_id = ?",
                policyId);
        jdbc.update("DELETE FROM rule WHERE code LIKE ?", codePattern);

        // 本体/控制点挂在义务上，义务再挂条款，顺序不能反
        jdbc.update("""
                DELETE FROM control_point cp
                USING obligation o, clause c
                WHERE cp.obligation_id = o.id AND o.clause_id = c.id AND c.policy_id = ?
                """, policyId);
        jdbc.update("""
                DELETE FROM ontology_placement op
                USING obligation o, clause c
                WHERE op.obligation_id = o.id AND o.clause_id = c.id AND c.policy_id = ?
                """, policyId);
        jdbc.update("DELETE FROM obligation o USING clause c WHERE o.clause_id = c.id AND c.policy_id = ?",
                policyId);

        // 向量与嵌入任务没有 ON DELETE 级联到 policy，必须按 chunk 显式清
        jdbc.update("""
                DELETE FROM policy_chunk_embedding e
                USING policy_chunk ch
                WHERE e.chunk_id = ch.id AND ch.policy_id = ?
                """, policyId);
        jdbc.update("""
                DELETE FROM embedding_job j
                USING policy_chunk ch
                WHERE j.chunk_id = ch.id AND ch.policy_id = ?
                """, policyId);
        jdbc.update("DELETE FROM policy_qa WHERE policy_id = ?", policyId);
        jdbc.update("DELETE FROM policy_chunk WHERE policy_id = ?", policyId);
        jdbc.update("DELETE FROM clause WHERE policy_id = ?", policyId);

        for (PolicySourceFile file : files) {
            jdbc.update("DELETE FROM policy_source_file WHERE id = ?", file.getId());
        }
        policyMapper.deleteById(policyId);

        // 删除必须留痕：审计写失败就让整个事务回滚，避免出现“数据没了、记录也没了”
        PolicyAudit sink = auditProvider.getIfAvailable();
        if (sink != null) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("title", policy.getTitle());
            payload.put("docNo", policy.getDocNo());
            payload.put("libraryId", policy.getLibraryId());
            payload.put("sourceType", policy.getSourceType());
            payload.put("actorId", actorId);
            payload.put("clauses", clauses);
            payload.put("chunks", chunks);
            payload.put("qas", qas);
            payload.put("rules", rules);
            payload.put("files", files.size());
            sink.record("POLICY_DELETE", policyId, payload);
        }

        List<String> paths = files.stream()
                .map(PolicySourceFile::getStoragePath)
                .filter(p -> p != null && !p.isBlank())
                .toList();
        deleteFilesAfterCommit(paths);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policyId", policyId);
        out.put("clauses", clauses);
        out.put("chunks", chunks);
        out.put("qas", qas);
        out.put("rules", rules);
        out.put("files", files.size());
        log.info("policy deleted policyId={} actorId={} clauses={} chunks={} qas={} rules={} files={}",
                policyId, actorId, clauses, chunks, qas, rules, files.size());
        return out;
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    /** 原文件可能通过 policy.policy_id 或 policy.source_file_id 两条路径关联，按 id 去重。 */
    private List<PolicySourceFile> sourceFiles(Policy policy) {
        Set<Long> seen = new LinkedHashSet<>();
        List<PolicySourceFile> out = new ArrayList<>();
        for (PolicySourceFile row : sourceFileMapper.selectList(new LambdaQueryWrapper<PolicySourceFile>()
                .eq(PolicySourceFile::getPolicyId, policy.getId()))) {
            if (row.getId() != null && seen.add(row.getId())) {
                out.add(row);
            }
        }
        if (policy.getSourceFileId() != null && seen.add(policy.getSourceFileId())) {
            PolicySourceFile row = sourceFileMapper.selectById(policy.getSourceFileId());
            if (row != null) {
                out.add(row);
            }
        }
        return out;
    }

    /** 磁盘文件不在数据库事务里：提交成功后再删，回滚时不会误删原文件。 */
    private void deleteFilesAfterCommit(List<String> paths) {
        if (paths.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    paths.forEach(storage::deleteQuietly);
                }
            });
        } else {
            paths.forEach(storage::deleteQuietly);
        }
    }
}
