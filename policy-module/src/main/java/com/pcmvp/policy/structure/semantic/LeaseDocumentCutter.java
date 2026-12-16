package com.pcmvp.policy.structure.semantic;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.domain.PolicyChunk;
import com.pcmvp.policy.mapper.ClauseItemMapper;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.PolicyChunkMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.search.ChunkIndexer;
import com.pcmvp.policy.structure.Hashes;
import com.pcmvp.policy.structure.parser.DocumentNode;
import com.pcmvp.policy.structure.parser.ParserProfileRegistry;
import com.pcmvp.policy.structure.parser.ShadowParseResult;
import com.pcmvp.policy.structure.parser.ShadowParseService;
import com.pcmvp.policy.structure.semantic.persist.SemanticPersistService;
import com.pcmvp.rule.domain.RulePredicate;
import com.pcmvp.rule.mapper.RulePredicateMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把租赁政策按条内节点切成 chunk 和 clause_item。规则只由 LLM 拆解管线（DecomposeService）生成，
 * 本管线不再写规则，避免双管线并存造成同义规则重复。
 *
 * <p>不删除行。消失的 chunk 只停用，消失的条款项只标 inactive。已发布规则不动。
 * 所有政策统一走本管线，编号体例由通用 default profile 表达，禁止按政策/政策 ID 定制。
 */
@Service
public class LeaseDocumentCutter {

    private static final Logger log = LoggerFactory.getLogger(LeaseDocumentCutter.class);

    private final PolicyMapper policyMapper;
    private final ClauseMapper clauseMapper;
    private final ClauseItemMapper itemMapper;
    private final PolicyChunkMapper chunkMapper;
    private final RulePredicateMapper predicateMapper;
    private final SemanticLexiconRegistry lexiconRegistry;
    private final ShadowParseService parseService;
    private final ParserProfileRegistry profileRegistry;
    private final LeaseSemanticAnalyzer analyzer;
    private final SemanticPersistService semanticPersist;
    private final ChunkIndexer indexer;

    public LeaseDocumentCutter(PolicyMapper policyMapper, ClauseMapper clauseMapper,
                               ClauseItemMapper itemMapper, PolicyChunkMapper chunkMapper,
                               RulePredicateMapper predicateMapper, SemanticLexiconRegistry lexiconRegistry,
                               ShadowParseService parseService, ParserProfileRegistry profileRegistry,
                               LeaseSemanticAnalyzer analyzer,
                               SemanticPersistService semanticPersist, ChunkIndexer indexer) {
        this.policyMapper = policyMapper;
        this.clauseMapper = clauseMapper;
        this.itemMapper = itemMapper;
        this.chunkMapper = chunkMapper;
        this.predicateMapper = predicateMapper;
        this.lexiconRegistry = lexiconRegistry;
        this.parseService = parseService;
        this.profileRegistry = profileRegistry;
        this.analyzer = analyzer;
        this.semanticPersist = semanticPersist;
        this.indexer = indexer;
    }

    public List<CutSummary> cutAllPolicies() {
        List<CutSummary> out = new ArrayList<>();
        List<Policy> policies = policyMapper.selectList(new LambdaQueryWrapper<Policy>().orderByAsc(Policy::getId));
        for (Policy policy : policies) {
            out.add(cut(policy.getId()));
        }
        return out;
    }

    @Transactional
    public CutSummary cut(Long policyId) {
        Policy policy = policyMapper.selectById(policyId);
        if (policy == null) {
            throw new IllegalArgumentException("policy not found: " + policyId);
        }
        String profile = profileRegistry.defaultCode();
        semanticPersist.persist(policyId, profile);
        ShadowParseResult parsed = parseService.parsePolicy(policyId, profile);
        SemanticResult semantic = analyzer.analyze(parsed.nodes());
        Map<String, String> roles = ClauseProjectionPlanner.rolesOf(semantic);
        Map<String, RoleAssignment> roleByKey = new LinkedHashMap<>();
        for (RoleAssignment role : semantic.roles()) {
            roleByKey.put(role.nodeKey(), role);
        }
        Map<String, DocumentNode> byKey = new LinkedHashMap<>();
        for (DocumentNode node : parsed.nodes()) {
            byKey.put(node.nodeKey(), node);
        }
        List<ClauseProjectionPlanner.Op> ops = ClauseProjectionPlanner.plan(parsed.nodes(), roles, Set.of());
        Map<Long, Clause> clauses = new LinkedHashMap<>();
        for (Clause clause : clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                .eq(Clause::getPolicyId, policyId)
                .eq(Clause::getStatus, "active"))) {
            clauses.put(clause.getId(), clause);
        }
        // PERMISSION 项与其例外谓词的绑定：与 writePredicates 同一 binding 匹配结果，供覆盖层对账例外引用。
        Map<String, String> predicateCodeByKey = new LinkedHashMap<>();
        for (RuleCandidate candidate : semantic.rules()) {
            if (RuleCandidate.PREDICATE.equals(candidate.kind()) && candidate.predicateCode() != null) {
                predicateCodeByKey.putIfAbsent(candidate.nodeKey(), candidate.predicateCode());
            }
        }

        int items = writeItems(policyId, ops, byKey, roleByKey, clauses, predicateCodeByKey);
        int chunks = writeChunks(policyId, ops, parsed.nodes(), byKey, roleByKey, clauses);
        writePredicates(policyId, semantic);
        log.info("lease cut done policyId={} profile={} nodes={} items={} chunks={}",
                policyId, profile, parsed.nodes().size(), items, chunks);
        // 有条款却切不出节点分片属于管线断链（如政策21事故），必须留痕而不是静默返回
        if (chunks == 0 && !clauses.isEmpty()) {
            log.warn("lease cut produced no chunks policyId={} profile={} clauses={}",
                    policyId, profile, clauses.size());
        }
        return new CutSummary(policyId, profile, parsed.nodes().size(), items, chunks);
    }

    private int writeItems(Long policyId, List<ClauseProjectionPlanner.Op> ops, Map<String, DocumentNode> byKey,
                           Map<String, RoleAssignment> roles, Map<Long, Clause> clauses,
                           Map<String, String> predicateCodeByKey) {
        List<ClauseItem> existing = itemMapper.selectList(new LambdaQueryWrapper<ClauseItem>()
                .eq(ClauseItem::getPolicyId, policyId));
        Map<String, ClauseItem> byItemKey = new LinkedHashMap<>();
        for (ClauseItem item : existing) {
            byItemKey.putIfAbsent(item.getClauseId() + ":" + item.getItemKey(), item);
        }
        Map<String, Long> ids = new LinkedHashMap<>();
        Set<String> kept = new LinkedHashSet<>();
        int seq = 0;
        int written = 0;
        for (ClauseProjectionPlanner.Op op : ops) {
            if (op.action() != ClauseProjectionPlanner.Action.UPSERT) {
                continue;
            }
            DocumentNode node = byKey.get(op.nodeKey());
            if (node == null || !clauses.containsKey(node.clauseId())) {
                continue;
            }
            seq++;
            String itemKey = node.nodeKey();
            kept.add(node.clauseId() + ":" + itemKey);
            ClauseItem item = byItemKey.get(node.clauseId() + ":" + itemKey);
            boolean created = item == null;
            if (created) {
                item = new ClauseItem();
                item.setPolicyId(policyId);
                item.setClauseId(node.clauseId());
                item.setItemKey(itemKey);
                item.setCreatedAt(LocalDateTime.now());
            }
            RoleAssignment role = roles.get(node.nodeKey());
            item.setItemNo(node.marker() == null || node.marker().isBlank() ? "段" : trim(node.marker(), 32));
            item.setSeq(seq);
            item.setItemText(node.text());
            item.setRole(trim(role == null ? LeaseSemanticAnalyzer.UNRESOLVED : role.role(), 16));
            item.setRoleReason(trim(role == null ? "" : role.reason(), 128));
            Clause clause = clauses.get(node.clauseId());
            item.setPageNo(clause == null ? null : clause.getPageNo());
            item.setCharStart(node.charStart());
            item.setCharEnd(node.charEnd());
            item.setContentHash(Hashes.sha256(node.text()));
            item.setStatus("active");
            String predicateCode = predicateCodeByKey.get(node.nodeKey());
            item.setPredicateCode(predicateCode);
            if (created) {
                itemMapper.insert(item);
            } else {
                itemMapper.updateById(item);
                // updateById 跳过 null 字段：绑定解除时显式清空，避免残留旧谓词。
                if (predicateCode == null) {
                    itemMapper.update(null, new LambdaUpdateWrapper<ClauseItem>()
                            .eq(ClauseItem::getId, item.getId())
                            .set(ClauseItem::getPredicateCode, null));
                }
            }
            ids.put(node.nodeKey(), item.getId());
            written++;
        }
        for (ClauseProjectionPlanner.Op op : ops) {
            DocumentNode node = byKey.get(op.nodeKey());
            if (node == null || node.parentKey() == null) {
                continue;
            }
            Long id = ids.get(node.nodeKey());
            Long parentId = ids.get(node.parentKey());
            if (id == null || parentId == null) {
                continue;
            }
            itemMapper.update(null, new LambdaUpdateWrapper<ClauseItem>()
                    .eq(ClauseItem::getId, id)
                    .set(ClauseItem::getParentId, parentId));
        }
        for (ClauseItem item : existing) {
            if (!"active".equals(item.getStatus())) {
                continue;
            }
            if (!kept.contains(item.getClauseId() + ":" + item.getItemKey())) {
                itemMapper.update(null, new LambdaUpdateWrapper<ClauseItem>()
                        .eq(ClauseItem::getId, item.getId())
                        .set(ClauseItem::getStatus, "inactive"));
            }
        }
        return written;
    }

    private int writeChunks(Long policyId, List<ClauseProjectionPlanner.Op> ops, List<DocumentNode> ordered,
                            Map<String, DocumentNode> byKey, Map<String, RoleAssignment> roles, Map<Long, Clause> clauses) {
        List<PolicyChunk> existing = chunkMapper.selectList(new LambdaQueryWrapper<PolicyChunk>()
                .eq(PolicyChunk::getPolicyId, policyId));
        Map<String, PolicyChunk> byChunkKey = new LinkedHashMap<>();
        for (PolicyChunk chunk : existing) {
            if (chunk.getChunkKey() != null) {
                byChunkKey.putIfAbsent(chunk.getChunkKey(), chunk);
            }
        }
        Set<String> kept = new LinkedHashSet<>();
        int seq = 0;
        int written = 0;
        for (ClauseProjectionPlanner.Op op : ops) {
            if (op.action() != ClauseProjectionPlanner.Action.UPSERT) {
                continue;
            }
            DocumentNode node = byKey.get(op.nodeKey());
            Clause clause = node == null ? null : clauses.get(node.clauseId());
            if (node == null || clause == null) {
                continue;
            }
            seq++;
            String chunkKey = "node:" + node.nodeKey();
            kept.add(chunkKey);
            RoleAssignment role = roles.get(node.nodeKey());
            String roleName = role == null ? "" : role.role();
            String parentText = analyzer.parentContext(node, byKey, ordered);
            String content = ChunkText.content(clause.getClauseNo(), node.marker(),
                    parentText.isBlank() ? null : parentText, node.text());
            boolean citable = !LeaseSemanticAnalyzer.NARRATIVE.equals(roleName);
            PolicyChunk chunk = byChunkKey.get(chunkKey);
            if (chunk == null) {
                chunk = new PolicyChunk();
                chunk.setPolicyId(policyId);
                chunk.setChunkKey(chunkKey);
                chunk.setCreatedAt(LocalDateTime.now());
                chunk.setRevisedBy("ai");
            }
            chunk.setSeq(seq);
            chunk.setClauseId(node.clauseId());
            chunk.setUnitType("clause");
            chunk.setPartNo(seq);
            chunk.setPath(clause.getClauseNo());
            chunk.setHeading(ChunkText.heading(clause.getClauseNo(),
                    ChunkText.sectionTitle(ordered, node), node.marker(), node.text()));
            chunk.setContent(content);
            chunk.setCharCount(content.length());
            chunk.setContentHash(Hashes.sha256(content));
            chunk.setEnabled(citable);
            chunk.setPageNo(clause.getPageNo());
            chunk.setRevisedBy("ai");
            if (chunk.getId() == null) {
                chunkMapper.insert(chunk);
            } else {
                chunkMapper.updateById(chunk);
            }
            if (Boolean.TRUE.equals(chunk.getEnabled())) {
                indexer.index(chunk, clause.getClauseNo());
            }
            written++;
        }
        for (PolicyChunk chunk : existing) {
            String type = chunk.getUnitType();
            boolean clauseChunk = type == null || "clause".equals(type);
            if (!clauseChunk || kept.contains(chunk.getChunkKey())) {
                continue;
            }
            if (Boolean.TRUE.equals(chunk.getEnabled())) {
                chunk.setEnabled(false);
                chunkMapper.updateById(chunk);
            }
        }
        return written;
    }

    void writePredicates(Long policyId, SemanticResult semantic) {
        if (lexiconRegistry.lexicon().getPredicateBindings() == null) {
            return;
        }
        for (RuleCandidate candidate : semantic.rules()) {
            if (!RuleCandidate.PREDICATE.equals(candidate.kind()) || candidate.predicateCode() == null) {
                continue;
            }
            PredicateBinding binding = lexiconRegistry.lexicon().getPredicateBindings().stream()
                    .filter(item -> candidate.predicateCode().equals(item.getCode()))
                    .findFirst()
                    .orElse(null);
            if (binding == null) {
                continue;
            }
            boolean hasBranches = binding.getBranches() != null && !binding.getBranches().isBlank();
            boolean hasDerivedField = binding.getDerivedField() != null && !binding.getDerivedField().isBlank();
            if (!hasBranches && !hasDerivedField) {
                continue;
            }
            // 谓词定义按 code 全局唯一（词表是单一来源），不能被已有行（含迁移种子行）挡住更新。
            RulePredicate existing = predicateMapper.selectOne(new LambdaQueryWrapper<RulePredicate>()
                    .eq(RulePredicate::getCode, binding.getCode())
                    .last("LIMIT 1"));
            if (existing == null) {
                if (!hasBranches) {
                    continue;
                }
                RulePredicate row = new RulePredicate();
                row.setPolicyId(policyId);
                row.setCode(binding.getCode());
                row.setName(binding.getName() == null ? binding.getCode() : binding.getName());
                row.setArticleNo(binding.getArticleNo());
                row.setValueType(binding.getValueType() == null ? "ENUM" : binding.getValueType());
                row.setDerivedField(binding.getDerivedField());
                row.setBranches(binding.getBranches());
                row.setAppliesField(binding.getAppliesField());
                row.setAppliesValue(binding.getAppliesValue());
                row.setEnabled(true);
                row.setCreatedAt(LocalDateTime.now());
                predicateMapper.insert(row);
            } else {
                // 谓词配置是单一来源：已有行同步覆盖分支/派生字段/适用方式，不能只在为空时更新。
                String name = binding.getName() == null || binding.getName().isBlank()
                        ? existing.getName() : binding.getName();
                String valueType = binding.getValueType() == null || binding.getValueType().isBlank()
                        ? (existing.getValueType() == null ? "ENUM" : existing.getValueType()) : binding.getValueType();
                String derivedField = hasDerivedField ? binding.getDerivedField() : existing.getDerivedField();
                String branches = hasBranches ? binding.getBranches() : existing.getBranches();
                predicateMapper.update(null, new LambdaUpdateWrapper<RulePredicate>()
                        .eq(RulePredicate::getId, existing.getId())
                        .set(RulePredicate::getName, name)
                        .set(RulePredicate::getValueType, valueType)
                        .set(RulePredicate::getDerivedField, derivedField)
                        .set(RulePredicate::getBranches, branches)
                        .set(RulePredicate::getAppliesField, binding.getAppliesField())
                        .set(RulePredicate::getAppliesValue, binding.getAppliesValue())
                        .set(RulePredicate::getEnabled, true));
            }
        }
    }

    private static String trim(String text, int max) {
        if (text == null) {
            return "";
        }
        String cleaned = text.replace('\n', ' ').trim();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }

    public record CutSummary(long policyId, String profile, int nodes, int items, int chunks) {
    }
}
