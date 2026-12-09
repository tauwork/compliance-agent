package com.pcmvp.policy.structure.semantic;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.pcmvp.policy.structure.parser.ShadowParseResult;
import com.pcmvp.policy.structure.parser.ShadowParseService;
import com.pcmvp.policy.structure.semantic.persist.SemanticPersistService;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RulePredicate;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RulePredicateMapper;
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
 * 把租赁政策按条内节点切成 chunk 和 clause_item，并把能落到字段上的 norm 写成草稿规则。
 *
 * <p>不删除行。消失的 chunk 只停用，消失的条款项只标 inactive。已发布规则不动。
 * 新文档进配置里的子库就走这套，编号体例不同时只改 document-cut.yml。
 */
@Service
public class LeaseDocumentCutter {

    private final DocumentCutConfig config;
    private final PolicyMapper policyMapper;
    private final ClauseMapper clauseMapper;
    private final ClauseItemMapper itemMapper;
    private final PolicyChunkMapper chunkMapper;
    private final RuleMapper ruleMapper;
    private final RulePredicateMapper predicateMapper;
    private final SemanticLexiconRegistry lexiconRegistry;
    private final ShadowParseService parseService;
    private final LeaseSemanticAnalyzer analyzer;
    private final SemanticPersistService semanticPersist;
    private final ChunkIndexer indexer;
    private final ObjectMapper json = new ObjectMapper();

    public LeaseDocumentCutter(DocumentCutConfig config, PolicyMapper policyMapper, ClauseMapper clauseMapper,
                               ClauseItemMapper itemMapper, PolicyChunkMapper chunkMapper, RuleMapper ruleMapper,
                               RulePredicateMapper predicateMapper, SemanticLexiconRegistry lexiconRegistry,
                               ShadowParseService parseService, LeaseSemanticAnalyzer analyzer,
                               SemanticPersistService semanticPersist, ChunkIndexer indexer) {
        this.config = config;
        this.policyMapper = policyMapper;
        this.clauseMapper = clauseMapper;
        this.itemMapper = itemMapper;
        this.chunkMapper = chunkMapper;
        this.ruleMapper = ruleMapper;
        this.predicateMapper = predicateMapper;
        this.lexiconRegistry = lexiconRegistry;
        this.parseService = parseService;
        this.analyzer = analyzer;
        this.semanticPersist = semanticPersist;
        this.indexer = indexer;
    }

    public boolean covers(Long policyId) {
        return config.covers(policyMapper.selectById(policyId));
    }

    public List<CutSummary> cutConfigured() {
        List<CutSummary> out = new ArrayList<>();
        List<Policy> policies = policyMapper.selectList(new LambdaQueryWrapper<Policy>().orderByAsc(Policy::getId));
        for (Policy policy : policies) {
            if (config.covers(policy)) {
                out.add(cut(policy.getId()));
            }
        }
        return out;
    }

    @Transactional
    public CutSummary cut(Long policyId) {
        Policy policy = policyMapper.selectById(policyId);
        if (policy == null) {
            throw new IllegalArgumentException("policy not found: " + policyId);
        }
        if (!config.covers(policy)) {
            throw new IllegalArgumentException("policy " + policyId + " is not in document-cut.yml");
        }
        String profile = config.profileFor(policyId);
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

        int items = writeItems(policyId, ops, byKey, roleByKey, clauses);
        int chunks = writeChunks(policyId, ops, parsed.nodes(), byKey, roleByKey, clauses);
        int rules = writeRules(policy, semantic, byKey, clauses);
        writePredicates(policyId, semantic);
        return new CutSummary(policyId, profile, parsed.nodes().size(), items, chunks, rules);
    }

    private int writeItems(Long policyId, List<ClauseProjectionPlanner.Op> ops, Map<String, DocumentNode> byKey,
                           Map<String, RoleAssignment> roles, Map<Long, Clause> clauses) {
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
            if (created) {
                itemMapper.insert(item);
            } else {
                itemMapper.updateById(item);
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
            DocumentNode parent = node.parentKey() == null ? null : byKey.get(node.parentKey());
            String content = ChunkText.content(clause.getClauseNo(), node.marker(),
                    parent == null ? null : parent.text(), node.text());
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

    private int writeRules(Policy policy, SemanticResult semantic, Map<String, DocumentNode> byKey,
                           Map<Long, Clause> clauses) {
        int written = 0;
        for (RuleCandidate candidate : semantic.rules()) {
            if (!RuleCandidate.FACT.equals(candidate.kind()) || candidate.field() == null) {
                continue;
            }
            DocumentNode node = byKey.get(candidate.nodeKey());
            if (node == null) {
                continue;
            }
            Clause clause = clauses.get(node.clauseId());
            String dedupe = "norm:" + policy.getId() + ":" + candidate.code() + ":" + candidate.nodeKey();
            Rule rule = ruleMapper.selectOne(new LambdaQueryWrapper<Rule>()
                    .eq(Rule::getDedupeKey, dedupe)
                    .last("LIMIT 1"));
            boolean created = rule == null;
            if (created) {
                rule = new Rule();
                rule.setCode(ruleCode(policy.getId(), candidate.code(), candidate.nodeKey()));
                rule.setStatus("draft");
                rule.setEnabled(false);
                rule.setVersion(1L);
                rule.setCreatedAt(LocalDateTime.now());
            }
            if ("published".equals(rule.getStatus())) {
                continue;
            }
            rule.setName(trim(candidate.name() == null ? candidate.code() : candidate.name(), 255));
            rule.setSeverity(candidate.severity() == null || candidate.severity().isBlank()
                    ? severity(candidate) : candidate.severity());
            List<RuleDsl.Term> terms = candidate.terms() == null || candidate.terms().isEmpty()
                    ? List.of(new RuleDsl.Term(candidate.field(), candidate.op(), candidate.value()))
                    : candidate.terms();
            rule.setDsl(RuleDsl.json(json, terms));
            rule.setClauseRef(clause == null ? null : trim(clause.getClauseNo(), 64));
            rule.setClauseId(node.clauseId());
            rule.setScenario(config.scenarioFor(policy));
            rule.setRuleKind("FACT");
            rule.setDedupeKey(dedupe);
            rule.setUpdatedAt(LocalDateTime.now());
            ClauseItem item = itemMapper.selectOne(new LambdaQueryWrapper<ClauseItem>()
                    .eq(ClauseItem::getClauseId, node.clauseId())
                    .eq(ClauseItem::getItemKey, node.nodeKey())
                    .last("LIMIT 1"));
            if (item != null) {
                rule.setItemId(item.getId());
            }
            if (created) {
                ruleMapper.insert(rule);
            } else {
                ruleMapper.updateById(rule);
            }
            written++;
        }
        return written;
    }

    private void writePredicates(Long policyId, SemanticResult semantic) {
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
            if (binding == null || binding.getBranches() == null || binding.getBranches().isBlank()) {
                continue;
            }
            RulePredicate existing = predicateMapper.selectOne(new LambdaQueryWrapper<RulePredicate>()
                    .eq(RulePredicate::getCode, binding.getCode())
                    .last("LIMIT 1"));
            if (existing != null) {
                continue;
            }
            RulePredicate row = new RulePredicate();
            row.setPolicyId(policyId);
            row.setCode(binding.getCode());
            row.setName(binding.getName() == null ? binding.getCode() : binding.getName());
            row.setArticleNo(binding.getArticleNo());
            row.setValueType(binding.getValueType() == null ? "ENUM" : binding.getValueType());
            row.setBranches(binding.getBranches());
            row.setEnabled(true);
            row.setCreatedAt(LocalDateTime.now());
            predicateMapper.insert(row);
        }
    }

    private static String severity(RuleCandidate candidate) {
        if ("property_status".equals(candidate.field()) || "gt".equals(candidate.op())) {
            return "红";
        }
        return "黄";
    }

    static String ruleCode(long policyId, String pattern, String nodeKey) {
        String hex = Hashes.sha256(pattern + "|" + nodeKey);
        String code = "N" + policyId + (hex == null ? "0" : hex.substring(0, 8));
        return code.length() <= 32 ? code : code.substring(0, 32);
    }

    private static String trim(String text, int max) {
        if (text == null) {
            return "";
        }
        String cleaned = text.replace('\n', ' ').trim();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }

    public record CutSummary(long policyId, String profile, int nodes, int items, int chunks, int draftRules) {
    }
}
