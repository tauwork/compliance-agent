package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pcmvp.audit.service.HashChainService;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.llm.UserContext;
import com.pcmvp.policy.classify.PolicyScenarioDetector;
import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.domain.ControlPoint;
import com.pcmvp.policy.domain.Obligation;
import com.pcmvp.policy.domain.Policy;
import com.pcmvp.policy.ingest.AnchorIndex;
import com.pcmvp.policy.ingest.AnchorService;
import com.pcmvp.policy.ingest.BlockCodec;
import com.pcmvp.policy.ingest.model.DocLocator;
import com.pcmvp.policy.mapper.ClauseMapper;
import com.pcmvp.policy.mapper.ControlPointMapper;
import com.pcmvp.policy.mapper.ObligationMapper;
import com.pcmvp.policy.mapper.PolicyMapper;
import com.pcmvp.policy.service.ClauseItemService;
import com.pcmvp.policy.service.ClauseReferenceResolver;
import com.pcmvp.policy.service.LegalReferenceService;
import com.pcmvp.policy.service.PolicyDocService;
import com.pcmvp.policy.service.RuleCoverageService;
import com.pcmvp.policy.structure.StructureProperties;
import com.pcmvp.policy.structure.semantic.DslCompanionRule;
import com.pcmvp.policy.structure.semantic.DslGroundRule;
import com.pcmvp.policy.structure.semantic.DslNameRule;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.service.RuleMergeKey;
import com.pcmvp.rule.service.RuleService;
import com.pcmvp.rule.service.RuleReviewPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 政策拆解流水线（K1 政策拆解五步法）。
 *
 * <p>结构层是确定性的；LLM 只负责语义抽取，且输出必须能回指稳定条款引用。
 * 综合政策按 clause.domain 分组生成规则：lease/asset/guarantee 分别进入对应规则集，
 * general 只保留义务，不强造可量化规则。
 */
@Service
public class DecomposeService {

    private static final Logger log = LoggerFactory.getLogger(DecomposeService.class);
    private static final String PROMPT_VERSION = "decompose-v2";
    private static final String RULE_PROMPT_VERSION = "rule-v17";
    /** 受限低阶交易方式 → 对应合法性派生字段（用于捆绑方式拆条与规则名补全）。 */
    private static final Map<String, String> LOW_TRADE_LAWFULNESS = Map.of(
            "SINGLE_SOURCE_NEGOTIATION", "single_source_lawfulness",
            "DIRECT_AGREEMENT", "direct_agreement_lawfulness");
    /** 程序性「不得直接采用」表述短语：含这些短语的条款项不作为规则点（「直接」无法用字段表达）。 */
    private static final List<String> DIRECT_PROCEDURE_PHRASES = List.of("不得直接采用");
    /**
     * 规避公开招租行为短语：字段指南没有「化整为零/分割出租规避」的事实字段，
     * 含这些短语的条款项不得退化为仅 lease_method 条件，按缺少事实落 gap。
     */
    private static final List<String> UNSUPPORTED_CONDUCT_FACT_PHRASES = List.of("化整为零", "规避公开招租", "分割出租");

    /**
     * LLM 拆解的 prompt 追溯版本：指南（field-guide.yml）内容哈希自动并入，
     * 指南一变 prompt_version 即变，不依赖人工 bump；RULE_PROMPT_VERSION 只在
     * Java 侧 prompt 骨架变更时才需要 bump（列宽 VARCHAR(32)：8 + 12 位哈希 = 20）。
     */
    private String rulePromptVersion() {
        return RULE_PROMPT_VERSION + "-" + fieldGuideRegistry.contentHash();
    }

    private final PolicyMapper policyMapper;
    private final ClauseMapper clauseMapper;
    private final ObligationMapper obligationMapper;
    private final ControlPointMapper controlPointMapper;
    private final RuleMapper ruleMapper;
    private final RuleSourceMapper ruleSourceMapper;
    private final RuleService ruleService;
    private final DeepSeekClient llm;
    private final HashChainService chain;
    private final AnchorService anchors;
    private final BlockCodec codec;
    private final PolicyDocService policyDocService;
    private final RuleCoverageService coverage;
    private final ClauseItemService clauseItems;
    private final LegalReferenceService legalRefs;
    private final ClauseReferenceResolver referenceResolver;
    private final StructureProperties structureProps;
    private final JdbcTemplate jdbc;
    private final PolicyScenarioDetector scenarioDetector;
    private final RuleDecomposeGate ruleGate;
    private final com.pcmvp.policy.structure.semantic.RuleTemplateEngine ruleTemplateEngine;
    private final com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry lexiconRegistry;
    private final FieldGuideRegistry fieldGuideRegistry;
    private final ObjectMapper om = new ObjectMapper();

    /**
     * 拆解时并发的 LLM 批次上限。拆解耗时几乎全是 LLM 往返，且批与批互不依赖，
     * 并发执行收益最大；调大更快，但受模型/网关限流约束，默认 6。
     * 手动 new（单测）时字段保留默认值，不依赖 Spring 注入。
     */
    @Value("${app.decompose.llm-concurrency:6}")
    private int llmConcurrency = 6;

    public DecomposeService(PolicyMapper policyMapper, ClauseMapper clauseMapper,
                            ObligationMapper obligationMapper, ControlPointMapper controlPointMapper,
                            RuleMapper ruleMapper, RuleSourceMapper ruleSourceMapper, RuleService ruleService,
                            DeepSeekClient llm, HashChainService chain, AnchorService anchors, BlockCodec codec,
                            PolicyDocService policyDocService, RuleCoverageService coverage,
                            ClauseItemService clauseItems, LegalReferenceService legalRefs,
                            ClauseReferenceResolver referenceResolver,
                            StructureProperties structureProps,
                            JdbcTemplate jdbc, PolicyScenarioDetector scenarioDetector,
                            RuleDecomposeGate ruleGate,
                            com.pcmvp.policy.structure.semantic.RuleTemplateEngine ruleTemplateEngine,
                            com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry lexiconRegistry,
                            FieldGuideRegistry fieldGuideRegistry) {
        this.policyMapper = policyMapper;
        this.clauseMapper = clauseMapper;
        this.obligationMapper = obligationMapper;
        this.controlPointMapper = controlPointMapper;
        this.ruleMapper = ruleMapper;
        this.ruleSourceMapper = ruleSourceMapper;
        this.ruleService = ruleService;
        this.llm = llm;
        this.chain = chain;
        this.anchors = anchors;
        this.codec = codec;
        this.policyDocService = policyDocService;
        this.coverage = coverage;
        this.clauseItems = clauseItems;
        this.legalRefs = legalRefs;
        this.referenceResolver = referenceResolver;
        this.structureProps = structureProps;
        this.jdbc = jdbc;
        this.scenarioDetector = scenarioDetector;
        this.ruleGate = ruleGate;
        this.ruleTemplateEngine = ruleTemplateEngine;
        this.lexiconRegistry = lexiconRegistry;
        this.fieldGuideRegistry = fieldGuideRegistry;
    }

    /** 触发拆解：同步执行五步。 */
    @Transactional
    public Map<String, Object> decompose(Long policyId) {
        long start = System.currentTimeMillis();
        Policy p = policyMapper.selectById(policyId);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        if (p.getSourceText() == null || p.getSourceText().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "政策全文为空，无法拆解");
        }
        anchors.requireConfirmed(policyId);
        clearDecomposeProducts(policyId);

        p.setStatus("decomposing");
        policyMapper.updateById(p);

        // ① 全文结构化（确定性）
        List<Clause> clauses = structuring(p);
        if (clauses.isEmpty()) {
            p.setStatus("draft");
            policyMapper.updateById(p);
            log.warn("policy decompose skipped: no clause recognized policyId={} chars={}",
                    policyId, p.getSourceText().length());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("policyId", policyId);
            out.put("mode", "skipped");
            out.put("clauses", 0);
            out.put("obligations", 0);
            out.put("ruleDrafts", 0);
            out.put("message", "未识别到条款：全文没有匹配到「第X条」等编号，暂无法生成条款与规则。"
                    + "支持第1条/第 1 条/第一条等写法，请检查编号体例或调整文本后重试。");
            return out;
        }

        // 先做条款业务域识别：综合政策后续要按 domain 分组生成规则
        PolicyScenarioDetector.Detection detection = classifyClauses(p, clauses);
        Map<Long, String> domains = domainMap(clauses);

        // ②+③+④ 要素抽取/义务/控制点（LLM 优先，降级启发式）
        String mode = "deepseek";
        boolean llmOk = false;
        if (llm.isConfigured()) {
            try {
                llmDecompose(p, clauses);
                llmOk = true;
            } catch (Exception e) {
                llmOk = false;
                log.warn("llm decompose failed policyId={} fallback=heuristic", policyId, e);
            }
        }
        if (!llmOk) {
            mode = "demo-fallback";
            heuristicDecompose(clauses);
        }

        // ⑤ 条内分项 + 项级规则草稿
        List<ClauseItem> items = clauseItems.rebuild(policyId);
        int legalRefCount = legalRefs.extract(policyId, items);
        coverage.reset(policyId);
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();
        List<Rule> drafts = new ArrayList<>();
        if (mode.equals("deepseek")) {
            try {
                drafts = ruleDraftsFromLlm(p, clauses, items, domains, gaps);
            } catch (Exception e) {
                log.warn("llm rule draft failed policyId={}", policyId, e);
                for (ClauseItem item : items) {
                    gaps.putIfAbsent(item.getId(),
                            RuleCoverageService.GapInfo.systemError("规则生成失败，可重新拆解"));
                }
            }
        } else {
            for (ClauseItem item : items) {
                gaps.put(item.getId(), RuleCoverageService.GapInfo.systemError("模型不可用，未生成规则"));
            }
        }
        List<Rule> stored = new ArrayList<>();
        List<Rule> candidates = new ArrayList<>();
        for (Rule r : drafts) {
            String domain = r.getClauseId() == null ? null : domains.get(r.getClauseId());
            if (domain == null || PolicyScenarioDetector.GENERAL.equals(domain)) {
                continue;
            }
            r.setScenario(domain);
            // 条线随政策走：草稿、归集、待办、合并都按这一条线隔离
            r.setLeaseSegment(p.getLeaseSegment());
            r.setEnabled(false);
            candidates.add(r);
        }
        RuleAdmission.Result admitted = ruleGate.classify(policyId, p.getLeaseSegment(), candidates);
        for (Rule r : admitted.toInsert()) {
            ruleService.place(r, p.getLeaseSegment());
            ruleMapper.insert(r);
            recordRuleSource(p, r, r.getScenario(), mode, r.getEvidenceQuote());
            stored.add(r);
        }
        ruleGate.save(policyId, admitted.decisions());
        Set<Long> ruleItemIds = new LinkedHashSet<>();
        for (Rule r : stored) {
            if (r.getItemId() != null) ruleItemIds.add(r.getItemId());
        }
        coverage.backfillItems(policyId, clauses, items, ruleItemIds, gaps, rulePromptVersion());
        Map<String, Object> coverageSummary = coverage.coverage(policyId);
        bindReviewScenario(p, stored);

        p.setClassification(detection.policyType());
        long obligationCount = obligationMapper.selectCount(new LambdaQueryWrapper<Obligation>()
                .in(Obligation::getClauseId, clauses.stream().map(Clause::getId).toList()));
        boolean noObligation = obligationCount == 0;
        p.setStatus(noObligation ? "draft" : "decomposed");
        policyMapper.updateById(p);

        chain.append("POLICY-" + policyId, "POLICY_DECOMPOSE", "decompose", String.valueOf(policyId),
                Map.of("clauses", clauses.size(), "items", items.size(), "ruleDrafts", stored.size(),
                        "legalRefs", legalRefCount, "mode", mode,
                        "classification", detection.policyType()));

        log.info("policy decompose completed policyId={} mode={} classification={} clauses={} items={} "
                        + "legalRefs={} obligations={} ruleDrafts={} gaps={} coverage={}% domains={} cost={}ms",
                policyId, mode, detection.policyType(), clauses.size(), items.size(), legalRefCount,
                obligationCount, stored.size(), coverageSummary.get("gap"), coverageSummary.get("coverageRate"),
                detection.domainStats(), System.currentTimeMillis() - start);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policyId", policyId);
        out.put("mode", mode);
        out.put("classification", detection.policyType());
        out.put("domains", detection.domainStats());
        out.put("clauses", clauses.size());
        out.put("items", items.size());
        out.put("legalRefs", legalRefCount);
        out.put("obligations", obligationCount);
        out.put("ruleDrafts", stored.size());
        out.put("gaps", coverageSummary.get("gap"));
        out.put("coverageRate", coverageSummary.get("coverageRate"));
        out.put("byReason", coverageSummary.get("byReason"));
        out.put("byRole", coverageSummary.get("byRole"));
        out.put("message", noObligation
                ? "拆解完成，但未生成任何义务。可能原因：条款引用未匹配、业务场景不匹配或内容无可抽取要素。"
                : "拆解完成：条款项 " + items.size() + " 个，生成规则 " + stored.size()
                        + " 条；其余按处置分类（规则/例外覆盖/核查清单/人工判断/不适用/待标注），未映射 "
                        + coverageSummary.get("gap") + " 项");
        return out;
    }

    /** 数值解释器已实现的操作符；含之外操作符的规则发布后无法判定，必须拦在 published 之外。
     *  must_state 已随旧内容核查链删除（C 批），declaration_material 规则一律用 submitted/stated。 */
    private static final Set<String> PUBLISHABLE_OPS = Set.of(
            "eq", "neq", "gt", "gte", "lt", "lte", "in", "not_in", "lt_field",
            "submitted", "stated");

    @Transactional
    public Map<String, Object> approve(Long policyId, boolean approved, String comment) {
        Policy p = policyMapper.selectById(policyId);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        List<Rule> drafts = ruleMapper.selectList(new LambdaQueryWrapper<Rule>()
                .eq(Rule::getStatus, "draft").like(Rule::getCode, "D-" + policyId + "-"));
        int published = 0;
        List<String> heldBack = new ArrayList<>();
        for (Rule r : drafts) {
            if (approved && !publishableDsl(r.getDsl())) {
                // 解释器未实现的操作符：保持草稿态，不进入预审。
                heldBack.add(r.getCode() == null ? String.valueOf(r.getId()) : r.getCode());
                log.warn("rule publish held back policyId={} rule={} reason=含未实现的 DSL 操作符 dsl={}",
                        policyId, r.getCode(), truncate(r.getDsl(), 200));
                continue;
            }
            r.setStatus(approved ? "published" : "rejected");
            r.touch();
            ruleMapper.updateById(r);
            if (approved) published++;
        }
        chain.append("POLICY-" + policyId, "POLICY_DECOMPOSE", approved ? "approve" : "reject",
                String.valueOf(policyId), Map.of("rules", drafts.size(), "comment", comment == null ? "" : comment));
        log.info("policy decompose gate policyId={} approved={} rulesHandled={} published={} heldBack={}",
                policyId, approved, drafts.size(), published, heldBack.size());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policyId", policyId);
        out.put("approved", approved);
        out.put("rulesHandled", drafts.size());
        out.put("published", published);
        out.put("heldBack", heldBack);
        out.put("heldBackReason", heldBack.isEmpty() ? null : "部分规则含未实现的 DSL 操作符，已保持草稿态");
        return out;
    }

    private boolean publishableDsl(String dslJson) {
        try {
            JsonNode arr = om.readTree(dslJson == null || dslJson.isBlank() ? "[]" : dslJson);
            if (arr == null || !arr.isArray() || arr.isEmpty()) return false;
            for (JsonNode c : arr) {
                if (!PUBLISHABLE_OPS.contains(c.path("op").asText())) return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------------- ① 全文结构化（确定性） ----------------

    /** 只认行首条号。正文里的“本法第二十二条”是引用，不能再切开。 */
    private static final Pattern CLAUSE_P = Pattern.compile(
            "(?m)^[\\s\\p{Z}\\uE003\\uE004]*(第[一二三四五六七八九十百零]+条)");

    static List<String> legacyClauseNos(String source) {
        if (source == null || source.isBlank()) {
            return List.of();
        }
        Matcher m = CLAUSE_P.matcher(source);
        List<String> nos = new ArrayList<>();
        while (m.find()) {
            nos.add(m.group(1));
        }
        return nos;
    }

    List<Clause> structuring(Policy p) {
        List<Clause> active = activeClauses(p.getId());
        if (!active.isEmpty()) {
            return active;
        }
        if (structureProps.isEnabled()) {
            policyDocService.rebuild(p.getId());
            active = activeClauses(p.getId());
            if (!active.isEmpty()) {
                return active;
            }
        }
        return legacyStructuring(p);
    }

    private List<Clause> activeClauses(Long policyId) {
        return clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                        .eq(Clause::getPolicyId, policyId)
                        .eq(Clause::getStatus, "active")
                        .orderByAsc(Clause::getId))
                .stream()
                .filter(c -> c.getContent() != null && !c.getContent().isBlank())
                .toList();
    }

    @Deprecated
    private List<Clause> legacyStructuring(Policy p) {
        String source = p.getSourceText();
        String[] parts = CLAUSE_P.split(source);
        List<String> nos = legacyClauseNos(source);

        List<Clause> pending = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < nos.size(); i++) {
            String content = i + 1 < parts.length ? parts[i + 1].trim() : "";
            content = content.replace('\uE003', ' ').replace('\uE004', ' ');
            content = content.replaceAll("\\s+", " ");
            if (content.isEmpty()) continue;
            Clause c = new Clause();
            c.setPolicyId(p.getId());
            c.setClauseNo(nos.get(i));
            c.setContent(content);
            c.setClauseType(classifyHeuristic(content));
            c.setRevisedBy("ai");
            pending.add(c);
            texts.add(content);
        }

        AnchorIndex index = anchors.load(p.getId());
        List<DocLocator> locators = index.locateAll(texts);
        for (int i = 0; i < pending.size(); i++) {
            Clause c = pending.get(i);
            DocLocator locator = locators.get(i);
            if (locator != null) {
                c.setPageNo(locator.page());
                c.setLocator(codec.toJson(locator));
            }
            clauseMapper.insert(c);
        }
        return pending;
    }

    private void clearDecomposeProducts(Long policyId) {
        List<Long> oldDraftIds = ruleMapper.selectList(new LambdaQueryWrapper<Rule>()
                        .likeRight(Rule::getCode, "D-" + policyId + "-")
                        .and(w -> w.ne(Rule::getStatus, "published").or().isNull(Rule::getStatus)))
                .stream().map(Rule::getId).toList();
        if (!oldDraftIds.isEmpty()) {
            deleteRuleReviews(oldDraftIds);
            ruleSourceMapper.delete(new LambdaQueryWrapper<RuleSource>()
                    .in(RuleSource::getRuleId, oldDraftIds));
            ruleMapper.deleteBatchIds(oldDraftIds);
        }
        List<Long> clauseIds = clauseMapper.selectList(
                        new LambdaQueryWrapper<Clause>().eq(Clause::getPolicyId, policyId))
                .stream().map(Clause::getId).toList();
        if (clauseIds.isEmpty()) {
            return;
        }
        List<Long> obligationIds = obligationMapper.selectList(
                        new LambdaQueryWrapper<Obligation>().in(Obligation::getClauseId, clauseIds))
                .stream().map(Obligation::getId).toList();
        if (!obligationIds.isEmpty()) {
            controlPointMapper.delete(new LambdaQueryWrapper<ControlPoint>()
                    .in(ControlPoint::getObligationId, obligationIds));
        }
        obligationMapper.delete(new LambdaQueryWrapper<Obligation>().in(Obligation::getClauseId, clauseIds));
    }

    /** 旧草稿被物理删除前同步清理引用它的待审核事项，避免 rule_review 留下悬空规则引用。 */
    void deleteRuleReviews(List<Long> ruleIds) {
        if (ruleIds == null || ruleIds.isEmpty()) {
            return;
        }
        String marks = String.join(",", java.util.Collections.nCopies(ruleIds.size(), "?"));
        Object[] args = new Object[ruleIds.size() * 3];
        for (int i = 0; i < ruleIds.size(); i++) {
            Long id = ruleIds.get(i);
            args[i] = id;
            args[ruleIds.size() + i] = id;
            args[2 * ruleIds.size() + i] = id;
        }
        int removed = jdbc.update("DELETE FROM rule_review"
                + " WHERE published_rule_id IN (" + marks + ")"
                + " OR draft_rule_id IN (" + marks + ")"
                + " OR other_rule_id IN (" + marks + ")", args);
        if (removed > 0) {
            log.info("rule reviews cleaned before deleting draft rules removed={} rules={}", removed, ruleIds);
        }
    }

    // ---------------- 条款引用与业务域 ----------------

    private PolicyScenarioDetector.Detection classifyClauses(Policy p, List<Clause> clauses) {
        List<PolicyScenarioDetector.ClauseInput> inputs = PolicyScenarioDetector.fromClauses(clauses);
        PolicyScenarioDetector.Detection detection =
                scenarioDetector.detectWithLlm(p.getTitle(), inputs);
        for (int i = 0; i < clauses.size(); i++) {
            Clause c = clauses.get(i);
            String ref = inputs.get(i).ref();
            PolicyScenarioDetector.Assignment a = detection.assignments().get(ref);
            String domain = a == null ? PolicyScenarioDetector.GENERAL : a.domain();
            if (!domain.equals(c.getDomain())) {
                c.setDomain(domain);
                clauseMapper.update(null, new LambdaUpdateWrapper<Clause>()
                        .eq(Clause::getId, c.getId())
                        .set(Clause::getDomain, domain));
            }
        }
        return detection;
    }

    private Map<Long, String> domainMap(List<Clause> clauses) {
        Map<Long, String> out = new LinkedHashMap<>();
        for (Clause c : clauses) {
            out.put(c.getId(), c.getDomain() == null ? PolicyScenarioDetector.GENERAL : c.getDomain());
        }
        return out;
    }

    private record ClauseRef(String ref, Clause clause) {
    }

    private List<ClauseRef> clauseRefs(List<Clause> clauses) {
        List<ClauseRef> out = new ArrayList<>();
        int i = 0;
        for (Clause c : clauses) {
            i++;
            out.add(new ClauseRef("C" + i, c));
        }
        return out;
    }

    private Clause resolveClause(List<ClauseRef> refs, JsonNode n,
                                 Map<String, Integer> seenRef, Map<String, Integer> seenNo,
                                 Map<String, Integer> seenTitle) {
        String ref = n.path("clauseRef").asText("");
        if (!ref.isBlank()) {
            for (ClauseRef r : refs) {
                if (ref.equalsIgnoreCase(r.ref())) {
                    return r.clause();
                }
            }
        }
        String no = n.path("clauseNo").asText("");
        String normalizedNo = normalizeRef(no);
        List<Clause> byNo = refs.stream().map(ClauseRef::clause)
                .filter(c -> normalizeRef(c.getClauseNo()).equals(normalizedNo))
                .toList();
        if (!byNo.isEmpty()) {
            int idx = seenNo.getOrDefault(normalizedNo, 0);
            seenNo.put(normalizedNo, idx + 1);
            return byNo.get(Math.min(idx, byNo.size() - 1));
        }
        String title = n.path("title").asText("");
        if (!title.isBlank()) {
            List<Clause> byTitle = refs.stream().map(ClauseRef::clause)
                    .filter(c -> title.equals(c.getTitle()))
                    .toList();
            if (!byTitle.isEmpty()) {
                int idx = seenTitle.getOrDefault(title, 0);
                seenTitle.put(title, idx + 1);
                return byTitle.get(Math.min(idx, byTitle.size() - 1));
            }
        }
        return null;
    }

    private static String normalizeRef(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\s+", "")
                .replaceAll("[、.．:：]+$", "");
        return s;
    }

    // ---------------- ②③④ LLM 路径 ----------------

    /** 义务抽取每批条款数：单次 prompt 不宜过长，分批后并发执行、最后统一落库。 */
    private static final int OBLIGATION_BATCH_SIZE = 10;

    /** 义务抽取的中间结果：解析阶段只产出数据，落库统一在主线程完成。 */
    private record ObligationDraft(Clause clause, String type, String description, String dept,
                                   String threshold, String deadline, String bizStage, String checkMode) {
    }

    /**
     * ②③ 要素抽取：按条款分批并发调用 LLM，全部成功后再统一落库。
     * <p>任何一批失败都抛错，由调用方整体降级为启发式（与单次调用时代的语义一致）；
     * 因为落库放在最后一步，不会出现「部分条款走 LLM、其余走启发式」的重复义务。
     */
    private void llmDecompose(Policy p, List<Clause> clauses) {
        List<ClauseRef> refs = clauseRefs(clauses);
        List<Callable<List<ObligationDraft>>> tasks = new ArrayList<>();
        for (int from = 0; from < refs.size(); from += OBLIGATION_BATCH_SIZE) {
            List<ClauseRef> batch = new ArrayList<>(
                    refs.subList(from, Math.min(refs.size(), from + OBLIGATION_BATCH_SIZE)));
            tasks.add(() -> extractObligations(p, batch));
        }
        List<List<ObligationDraft>> results;
        try {
            results = runParallel(tasks);
        } catch (Exception e) {
            throw new IllegalStateException("llm obligation extraction failed", e);
        }
        for (List<ObligationDraft> drafts : results) {
            persistObligations(drafts);
        }
    }

    /** 单批条款的义务抽取：只解析、不落库。 */
    private List<ObligationDraft> extractObligations(Policy p, List<ClauseRef> refs) {
        StringBuilder sb = new StringBuilder();
        sb.append("以下是《").append(p.getTitle()).append("》的条款列表，请逐条抽取义务并输出 JSON 数组。\n");
        sb.append("每项格式：{\"clauseRef\":\"C1\",\"type\":\"duty|forbid|procedure|authorize\",");
        sb.append("\"obligation\":\"义务描述\",\"dept\":\"责任部门\",\"threshold\":\"量化阈值（无则空）\",");
        sb.append("\"deadline\":\"时限（无则空）\",\"bizStage\":\"立项|评估|审批|交易|签约\",");
        sb.append("\"checkMode\":\"事前|事中|事后\"}\n");
        sb.append("dept 只填一个主要责任部门；deadline 只填时限短语，多项用顿号分隔；完整义务描述放在 obligation 中。\n");
        sb.append("必须原样返回输入中的 clauseRef，不要自行改写成条号。只输出 JSON 数组。\n");
        sb.append("条款列表：\n");
        for (ClauseRef ref : refs) {
            Clause c = ref.clause();
            sb.append('[').append(ref.ref()).append("] ").append(c.getClauseNo());
            if (c.getTitle() != null && !c.getTitle().isBlank()) {
                sb.append("（").append(c.getTitle()).append("）");
            }
            sb.append("\n").append(c.getContent()).append("\n");
        }
        String resp = llm.chat("decompose",
                "你是国资监管政策拆解专家，输出严格 JSON，不要 markdown 代码块。", sb.toString());
        if (resp == null || resp.startsWith("[LLM_UNAVAILABLE]")) {
            throw new IllegalStateException("llm unavailable");
        }
        JsonNode arr = parseJsonArray(resp);
        if (arr == null) throw new IllegalStateException("llm output not json");

        Map<String, Integer> seenRef = new LinkedHashMap<>();
        Map<String, Integer> seenNo = new LinkedHashMap<>();
        Map<String, Integer> seenTitle = new LinkedHashMap<>();
        List<ObligationDraft> out = new ArrayList<>();
        int skipped = 0;
        for (JsonNode n : arr) {
            Clause c = resolveClause(refs, n, seenRef, seenNo, seenTitle);
            if (c == null) {
                skipped++;
                log.warn("llm obligation clause ref not matched policyId={} clauseRef={} clauseNo={} title={}",
                        p.getId(), n.path("clauseRef").asText(""), n.path("clauseNo").asText(""),
                        n.path("title").asText(""));
                continue;
            }
            out.add(new ObligationDraft(c, n.path("type").asText(""),
                    n.path("obligation").asText(c.getContent()),
                    n.path("dept").asText("资产管理部"),
                    n.path("threshold").asText(""),
                    n.path("deadline").asText(""),
                    n.path("bizStage").asText("交易"),
                    n.path("checkMode").asText("事前")));
        }
        if (skipped > 0) {
            log.warn("llm obligation items skipped policyId={} skipped={} total={}",
                    p.getId(), skipped, arr.size());
        }
        return out;
    }

    /** 义务/控制点落库：保持主线程串行写库，避免与并发 LLM 调用争用连接。 */
    private void persistObligations(List<ObligationDraft> drafts) {
        for (ObligationDraft d : drafts) {
            Clause c = d.clause();
            if (d.type() != null && !d.type().isBlank()) {
                c.setClauseType(truncate(d.type(), 16));
                clauseMapper.updateById(c);
            }
            Obligation o = new Obligation();
            o.setClauseId(c.getId());
            o.setDescription(truncate(d.description(), 512));
            o.setDept(truncate(d.dept(), 255));
            o.setThreshold(truncate(d.threshold(), 128));
            o.setDeadline(truncate(d.deadline(), 255));
            o.setRevisedBy("ai");
            obligationMapper.insert(o);
            ControlPoint cp = new ControlPoint();
            cp.setObligationId(o.getId());
            cp.setBizStage(truncate(d.bizStage(), 32));
            cp.setCheckMode(truncate(d.checkMode(), 16));
            cp.setBindFields("");
            controlPointMapper.insert(cp);
        }
    }


    /**
     * 规则草稿的返回格式是 {@code {"rules":[...],"needs":[...]}}；
     * 模型仍按旧格式只返回数组时，原样当作 rules。
     */
    private JsonNode parseRuleDrafts(String s) {
        s = s.trim();
        int open = s.indexOf('{');
        int close = s.lastIndexOf('}');
        int bracket = s.indexOf('[');
        if (open >= 0 && close > open && (bracket < 0 || open < bracket)) {
            try {
                JsonNode obj = om.readTree(s.substring(open, close + 1));
                if (obj != null && obj.isObject()) {
                    return obj;
                }
            } catch (Exception e) {
                log.warn("parse llm json object failed length={}", s.length(), e);
            }
        }
        return parseJsonArray(s);
    }

    private JsonNode parseJsonArray(String s) {
        s = s.trim();
        int a = s.indexOf('[');
        int b = s.lastIndexOf(']');
        if (a < 0 || b <= a) return null;
        try {
            return om.readTree(s.substring(a, b + 1));
        } catch (Exception e) {
            log.warn("parse llm json array failed length={}", s.length(), e);
            return null;
        }
    }

    // ---------------- ②③④ 启发式降级路径 ----------------

    void heuristicDecompose(List<Clause> clauses) {
        for (Clause c : clauses) {
            Obligation o = new Obligation();
            o.setClauseId(c.getId());
            o.setDescription(c.getContent().length() > 200 ? c.getContent().substring(0, 200) : c.getContent());
            o.setDept(c.getContent().contains("决议") || c.getContent().contains("决策") ? "董事会办公室" : "资产管理部");
            o.setThreshold(extract(c.getContent(), "(\\d+(?:\\.\\d+)?)万元"));
            o.setDeadline(extract(c.getContent(), "(\\d+日内|\\d+年内|成交前|交易前|申报前|挂牌前)"));
            o.setRevisedBy("ai");
            obligationMapper.insert(o);
            ControlPoint cp = new ControlPoint();
            cp.setObligationId(o.getId());
            String stage = c.getContent().contains("评估") ? "评估"
                    : (c.getContent().contains("决议") || c.getContent().contains("决策")) ? "审批" : "交易";
            cp.setBizStage(stage);
            cp.setCheckMode(c.getContent().contains("成交") ? "事后" : "事前");
            cp.setBindFields("");
            controlPointMapper.insert(cp);
        }
    }

    private String extract(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m.group(1) : "";
    }

    // ---------------- ⑤ 规则草稿 ----------------

    /** 一批条款项的规则草稿结果：规则与缺口一起返回，由调用方串行合并，避免并发写共享集合。 */
    private record BatchResult(List<Rule> rules, Map<Long, RuleCoverageService.GapInfo> gaps,
                               Set<Rule> tieredRules) {
    }

    /** OTHER 桶被拒草稿的暂存：等同批列举档出现后确定性改写为补集（2026-12-14 定案，无人工介入）。 */
    private record OtherBucketDraft(String ruleName, boolean reviewRequired, String quote,
                                    Clause clause, ClauseItem item, String domain, JsonNode dsl,
                                    String checkHint, String itemGround) {
    }

    /** 规则草稿批次任务：条款 + 业务域 + 该批条款项。 */
    private record RuleBatch(Clause clause, String domain, List<ClauseItem> items) {
    }

    private List<Rule> ruleDraftsFromLlm(Policy p, List<Clause> clauses, List<ClauseItem> items,
                                          Map<Long, String> domains,
                                          Map<Long, RuleCoverageService.GapInfo> gaps) {
        Map<Long, List<ClauseItem>> byClause = new LinkedHashMap<>();
        for (ClauseItem item : items) {
            byClause.computeIfAbsent(item.getClauseId(), k -> new ArrayList<>()).add(item);
        }
        List<Rule> out = new ArrayList<>();
        Set<Rule> tieredRules = Collections.newSetFromMap(new IdentityHashMap<>());
        // 模板优先占位：配置化模板先进入去重表，LLM 只补充模板未覆盖的情形，
        // 避免同一条件被 LLM 先占用、导致规则挂到错误条款项上。
        out.addAll(templateRules(p, clauses, items, domains));

        // 批与批之间互不依赖：并发调用 LLM，结果按条款/批次顺序合并，规则编码仍保持确定性。
        List<RuleBatch> batches = new ArrayList<>();
        for (Clause c : clauses) {
            String domain = domains.get(c.getId());
            if (domain == null || PolicyScenarioDetector.GENERAL.equals(domain)) continue;
            List<ClauseItem> list = byClause.get(c.getId());
            if (list == null || list.isEmpty()) continue;
            for (int from = 0; from < list.size(); from += ITEM_BATCH_SIZE) {
                List<ClauseItem> batch = new ArrayList<>(
                        list.subList(from, Math.min(list.size(), from + ITEM_BATCH_SIZE)));
                batches.add(new RuleBatch(c, domain, batch));
            }
        }
        List<Callable<BatchResult>> tasks = new ArrayList<>(batches.size());
        for (RuleBatch batch : batches) {
            tasks.add(() -> ruleDraftsForItems(p, batch.domain(), batch.clause(), batch.items(), clauses, items));
        }
        List<BatchResult> results;
        try {
            results = runParallel(tasks);
        } catch (Exception e) {
            throw new IllegalStateException("parallel rule drafting failed", e);
        }
        for (BatchResult result : results) {
            out.addAll(result.rules());
            tieredRules.addAll(result.tieredRules());
            gaps.putAll(result.gaps());
        }
        out = dedupeClauseDrafts(out, tieredRules);
        int index = nextRuleIndex(p.getId());
        for (Rule r : out) {
            r.setCode("D-" + p.getId() + "-" + (index++));
        }
        return out;
    }

    /** 配置化规则模板：semantic-roles.yml 的 ruleTemplates，按条款号/项号/文本/角色匹配 clause_item。 */
    private List<Rule> templateRules(Policy p, List<Clause> clauses, List<ClauseItem> items,
                                      Map<Long, String> domains) {
        Map<Long, Clause> clauseMap = new LinkedHashMap<>();
        for (Clause c : clauses) clauseMap.put(c.getId(), c);
        List<Rule> out = new ArrayList<>();
        for (ClauseItem item : items) {
            Clause c = clauseMap.get(item.getClauseId());
            if (c == null) continue;
            String domain = domains.get(c.getId());
            if (domain == null || PolicyScenarioDetector.GENERAL.equals(domain)) continue;
            for (var m : ruleTemplateEngine.match(
                    c.getClauseNo(), c.getContent(), item.getItemNo(), item.getRole(), item.getItemText())) {
                Rule r = new Rule();
                r.setName(m.name());
                r.setReviewRequired(m.reviewRequired());
                r.setDsl(m.dslJson());
                r.setClauseRef(c.getClauseNo());
                r.setClauseId(c.getId());
                r.setItemId(item.getId());
                r.setRuleKind("FACT");
                r.setDedupeKey(dedupeKey(domain, m.dslJson()));
                r.setScenario(domain);
                r.setStatus("draft");
                r.setEnabled(true);
                r.setVersion(1L);
                r.setEvidenceQuote(item.getItemText());
                applyPolicyLayer(r, p);
                out.add(r);
            }
        }
        return out;
    }

    /** 每批 item 数：同一批内 item 引用不容易漂移。 */
    private static final int ITEM_BATCH_SIZE = 12;
    /** 「缺事实」说明的最大长度，超过的视为模型跑题，丢弃。 */
    private static final int MAX_FACT_CHARS = 100;

    /** 规则拆解 prompt 的固定指令段（含场景字段指南）；条款项清单与引用条款由调用方追加。 */
    String ruleDraftInstructions(Clause clause, String domain, int batchSize) {
        StringBuilder sb = new StringBuilder();
        sb.append("以下是").append(clause.getClauseNo()).append("的条款项，业务域 ").append(domain)
                .append("，本批共 ").append(batchSize).append(" 项。\n");
        sb.append("请仅对可量化判定的项生成规则 DSL 草稿，输出一个 JSON 对象：{\"rules\":[规则],\"needs\":[缺事实说明]}，没有内容时给空数组。\n");
        sb.append("rules 的每项：\n");
        sb.append("{\"itemRef\":\"<itemKey>\",\"name\":\"规则名\",\"reviewRequired\":true|false,");
        sb.append("\"evidenceQuote\":\"逐字摘自该项原文的依据片段\",");
        sb.append("\"checkHint\":\"reviewRequired=true 的规则命中时给审核员的人工核查提示，仅 reviewRequired=true 填写，一句中文\",");
        sb.append("\"dsl\":[{\"field\":\"字段名\",\"op\":\"eq|neq|gt|gte|lt|lte|in|lt_field\",\"value\":值}]}\n");
        sb.append("reviewRequired 口径：false=条件成立即确定违规，不得填写 checkHint；true=条件成立表示存在违规嫌疑或例外/无法核验/关键事实缺失、需要审核员人工复核（如材料/报告已提供但无法判断是否合格、存在未核实例外、UNVERIFIABLE 取值），必须填写 checkHint 说明人工核查什么。\n");
        sb.append("同一项若包含用「且」连接的多个独立禁止/条件要求（如免租期与期限是两个条件），必须分别生成规则并共用同一 itemRef，不得合并或丢弃。\n");
        sb.append("条款原文明确只适用于某种业务情形/阶段/主体时（包括该项的上级条款项/父级引导句限定的适用范围，上级限定的范围同样约束其下所有子项），字段指南有对应适用范围字段时，规则 DSL 前部必须把该条件作为前置条件（例如字段指南中的生命周期/签约类型字段）；具体用哪个字段以字段指南说明为准。\n");
        sb.append("字段间比较方向：lt_field 表示「字段值 < value 指向的字段值」，方向必须对应违规命中条件；要求「本次不得超过原值」时写成「原值字段 lt_field 本次字段」。\n");
        sb.append("字段与取值域（value 必须严格取下列枚举值，禁止自造取值）：\n");
        appendFieldGuide(sb, domain);
        sb.append("【核验状态枚举拆确定违规/需人工复核】若字段指南中某枚举字段声明了「无法判断」取值（unknownValue）或说明包含未提供/不合格/无法判断等核验状态，且条款要求某材料/报告合格或经第三方评估/审批确定的：确定不满足的取值生成 reviewRequired=false 规则；无法判断的取值生成 reviewRequired=true 规则并填写 checkHint；不得用 declaration_material 的 submitted/stated 替代；字段和取值域一律以字段指南为准。字段指南没有对应状态字段时才写入 needs。\n");
        sb.append("needs 的每项：{\"itemRef\":\"<itemKey>\",\"neededFact\":\"判定该项所必需、但字段指南里没有的事实，写成一句可用「是/否」回答的话，例如：该文件是否写明了本项要求的内容\",");
        sb.append("\"reviewRequired\":true|false,\"evidenceQuote\":\"逐字摘自该项原文的依据片段\"}\n");
        sb.append("【应提交材料 / 应载明内容类条款的统一表达】\n");
        sb.append("条款要求单位提交、提供、附上、出具某份材料/文件/报告/证明/意见/方案/批文/承诺函，");
        sb.append("或要求合同/文件应当载明、写明、明确、包括某些内容时，不要用其他字段表达，也不要自造字段，");
        sb.append("统一按下面两种形态生成规则：\n");
        sb.append("1. 要求提交该材料：dsl 写 [{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"<材料名>\"}]。");
        sb.append("材料名取该项原文中出现的规范材料本体名称：去掉「书面」「正式」等不改变材料本质的修饰词，必须仍是原文中连续出现的文本，");
        sb.append("同一份材料在各规则中应使用同一名称；原文没有明确名称时照抄原文指称（如「主管部门或财政部门要求的其他材料」），不得脱离原文概括或编造。\n");
        sb.append("2. 要求该材料或合同/文件写明某些内容：dsl 写 [{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"<材料/合同/文件名>\",\"content\":\"<应写明的内容>\"}]。");
        sb.append("文件名称取该项原文或同一条款原文（子项只写内容、名称出现在引导段时，取引导段中的原文名称）中出现的规范文件本体名称，");
        sb.append("规则同上：去掉非必要修饰词、保持原文连续子串、同一份文件在各规则中名称一致；");
        sb.append("content 逐字取自该项原文；同一材料的各项内容拆成多条规则，一条 content 一条。\n");
        sb.append("3. 提交带有条件时（如「公开招租的，提供底价依据」「属事业单位办公用房的，应附…意见」），");
        sb.append("把条件用既有字段写在 dsl 前部，value 仍只填材料本身；");
        sb.append("若该条件前提在字段指南中没有能表达的既有字段，不得省略条件只生成 declaration_material 规则，");
        sb.append("应把缺少的前提事实写进 needs（该项不生成规则）。\n");
        sb.append("4. value（含去修饰后的规范名称）和 content 都必须能在条款原文中逐字找到，找不到的写法会被校验拦截。\n");
        sb.append("5. 材料类规则禁止使用 must_state；材料名永远写进 value，禁止自造「XX材料是否提交」之类的新字段。\n");
        sb.append("6. submitted/stated 只用于「要求提交某材料」和「要求合同/文件里写出某内容」两类要求。");
        sb.append("条款对合同或事项本身提出实质条件、禁止性要求或行为要求的（如「不得超出…」「不得约定…」「不得超过…」「应当经具有…资质的机构评估/审批/同意确定」「应当由双方签字」），");
        sb.append("即使位于「签订XX合同应当满足以下条件」「合同应当符合下列要求」这类引导句下，也不是合同应载明内容，不得用 submitted/stated 表达——");
        sb.append("字段指南有能表达该事实的字段就用该字段，没有就写进 needs。");
        sb.append("判断方法：把子项放回引导句。原文要求文件或审核内容里写出某事项时用 stated；要求「合同/事项本身必须满足某条件」的不用 stated。\n");
        sb.append("引导句是「……内容包括」「……包括但不限于」「主要内容包括」，后面列出具体事项时，这些子项就是应载明内容，必须逐条生成 stated 规则，不要写进 needs。");
        sb.append("value 取引导句里「包括」二字之前的原文指称，例如「续约审核内容包括但不限于」的 value 是「续约审核内容」，「招租方案应当……主要内容包括」的 value 是「招租方案」；");
        sb.append("不得把指称改写成原文里没有的「审核材料」「申请表」。content 逐字取子项原文，去掉末尾分号。");
        sb.append("子项正文是「其他情形」「其他条款」时不生成。引导句自身不单独生成规则。\n");
        sb.append("7. 只规定时限或行为、字段指南里没有能表达该事实的字段的项（如「在…之日起N日内签订/完成/报送」），");
        sb.append("不要用 submitted/stated 近似替代，写进 needs 说明缺少的事实；");
        sb.append("若该句只是引出下列应载明内容的引导段，内容要求按下列子项逐条生成 stated 规则，");
        sb.append("引导段本身含有时限/行为要求且无字段可表达时，按本条写 needs。\n");
        sb.append("8. 条款以「化整为零」「分割出租」等方式规避公开招租为核心行为要件，而字段指南没有对应行为事实字段时，");
        sb.append("不得退化为仅 lease_method 等相近字段条件，写进 needs 说明缺少的事实（如是否以化整为零或分割出租方式规避公开招租）；");
        sb.append("条款出现「符合前款所述范围」时，规则必须回填前款规定的门槛条件（用途、面积、月租金底价等），不得省略。\n");
        sb.append("除上面「应提交材料 / 应载明内容」的形态外，字段指南里没有能表达某项的字段时，不要硬套含义相近的字段，也不要自造字段名，把该项写进 needs。\n");
        sb.append("同一项不能同时出现在 rules 和 needs。\n");
        sb.append("引导句只用来引出后面的项。「包括但不限于」「主要内容包括」「审核事项包括」只说明清单没有列完，已列出的子项按各自原文判断，不要因为这几个字整段跳过。\n");
        sb.append("以冒号结尾、只用来引出下列各项的句子，本身不生成规则；这句里另外写了应当、不得，仍然要为那一项义务或禁止生成规则。\n");
        sb.append("字段指南里有能表达该项的字段时（哪怕只覆盖该项的一部分内容），必须生成规则，不要写进 needs；");
        sb.append("needs 只用于字段指南里完全没有对应字段的项。\n");
        sb.append("neededFact 只写事实本身，不要附带处理建议（如「需人工核查」）。\n");
        sb.append("【关键】规则 DSL 描述的是「违规命中条件」——规则命中即预警。\n");
        sb.append("项的处理分层：\n");
        sb.append("1. 已绑定例外谓词的合法情形项：仍不单独生成命中规则，只作为例外谓词分支，由引用它的违规规则联动判定。\n");
        sb.append("2. 带可判条件字段的允许选择项：可反向生成「违规命中条件」规则：");
        sb.append("条件成立 AND lease_trade_method 采用被排除的低阶方式 AND 对应 lawfulness 派生字段 eq UNVERIFIED → reviewRequired=true 并填写 checkHint 提示人工核查是否属于政策规定的合法适用情形；");
        sb.append("单一来源谈判（single_source_lawfulness）、直接协议（direct_agreement_lawfulness）的合法例外无法由材料自动确认，只生成这一条需人工复核的规则，不得生成 eq UNLAWFUL 的确定违规规则，也不得引用任何证明材料字段；");
        sb.append("nonpublic_lawfulness 仍按字段指南拆成 eq UNLAWFUL 与 eq UNVERIFIED 两条互斥规则；");
        sb.append("禁止使用 lawfulness neq LAWFUL / not_in [LAWFUL] 把不同处置混成一条；");
        sb.append("遵循就高不就低，允许集合内或更高竞争强度的方式不得写入违规命中条件；");
        sb.append("不得生成缺少例外派生字段的「裸判方式」规则。\n");
        sb.append("3. 文件应载明/明确某事项（如方案应当明确交易方式）：统一走 declaration_material 的 submitted/stated，不得用 lease_trade_method 取值 OTHER 判定「未明确」。\n");
        sb.append("4. OTHER（其他法定方式）不在自动违规判定集合内，不得生成自动违规规则。\n");
        sb.append("5. 原则禁止+合法例外+但书合并：同一事项同时含「原则上不得/应当…」（原则禁止）、「特定情形可以…」（合法例外）与「但合同/租赁合同应当明确…」（例外下的但书要求）时，合并为一条 reviewRequired=true 的规则：");
        sb.append("条件 = 原则字段条件（如 sublease_clause eq false）+ 例外证明字段条件（如 sublease_support neq COMPLETE，字段见字段指南）+ 但书内容对应的 declaration_material stated 条件；");
        sb.append("必须填写 checkHint 提示人工核验例外情形；不得拆成多条、不得省略任一条件，不得用 lawfulness 派生字段或 neq LAWFUL 合并红黄。\n");
        sb.append("6. 条款项含「如有」等可选表述（如「…（如有）」）的，不作为规则点，不生成规则。\n");
        sb.append("7. 该项正文就是「其他情形」「其他条款」这类兜底，或「本办法所称……是指」这类定义时，不生成规则。除此以外按原文判断，不要按角色名跳过。\n");
        sb.append("阈值不能写 0（例如 monthly_rent>0 会命中所有单据）；字段间比较必须用 lt_field。\n");
        sb.append("itemRef 必须原样返回输入中的值；evidenceQuote 必须逐字摘自该项，不得跨项拼接；");
        sb.append("阈值必须能在该项原文中找到（例如 120 个月需要原文出现 10 年）。只输出 JSON，不要其他文字。\n");
        return sb.toString();
    }

    private BatchResult ruleDraftsForItems(Policy p, String domain, Clause clause, List<ClauseItem> batch,
                                           List<Clause> allClauses, List<ClauseItem> allItems) {
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();
        List<Rule> out = new ArrayList<>();
        Set<Rule> tieredRules = Collections.newSetFromMap(new IdentityHashMap<>());
        List<OtherBucketDraft> otherBuckets = new ArrayList<>();
        // 跨条款引用解析：引用型条款项把被引条款原文注入 prompt，判定时并入被引条件。
        // 悬空引用不注入，归因仍走 missing_reference；机制通用，不按政策或条号写死。
        Map<Long, List<Clause>> refClausesByItem = new LinkedHashMap<>();
        Set<Long> injectedRefIds = new LinkedHashSet<>();
        List<Clause> injectedRefs = new ArrayList<>();
        for (ClauseItem item : batch) {
            List<Clause> targets = new ArrayList<>();
            for (ClauseReferenceResolver.ClauseRefResolution res : referenceResolver.resolve(item.getItemText(), allClauses)) {
                Clause target = res.target();
                if (target == null || target.getId() == null || target.getId().equals(clause.getId())) {
                    continue;
                }
                targets.add(target);
                if (injectedRefIds.add(target.getId())) {
                    injectedRefs.add(target);
                }
            }
            if (!targets.isEmpty()) {
                refClausesByItem.put(item.getId(), targets);
            }
        }
        StringBuilder sb = new StringBuilder(ruleDraftInstructions(clause, domain, batch.size()));
        appendClauseIntros(sb, clause, batch, allItems);
        sb.append("条款项：\n");
        Map<Long, ClauseItem> itemById = itemsById(allItems);
        for (ClauseItem item : batch) {
            sb.append(itemPromptBlock(item, clause, itemById));
        }
        if (!injectedRefs.isEmpty()) {
            sb.append("被引条款原文（引用型条款项判定时必须把被引条款的条件并入该项的判定；")
                    .append("其 evidenceQuote 可以逐字摘自被引条款原文）：\n");
            for (Clause ref : injectedRefs) {
                sb.append("[被引] ").append(ref.getClauseNo());
                if (ref.getTitle() != null && !ref.getTitle().isBlank()) {
                    sb.append("（").append(ref.getTitle()).append("）");
                }
                sb.append("：").append(truncate(ref.getContent(), 600)).append("\n");
            }
        }
        String resp = llm.chat("decompose",
                "你是规则引擎专家，输出严格 JSON，不要 markdown。", sb.toString());
        if (resp == null || resp.startsWith("[LLM_UNAVAILABLE]")) {
            log.warn("llm rule draft unavailable policyId={} clause={} items={}",
                    p.getId(), clause.getClauseNo(), batch.size());
            markItemSystemError(gaps, batch, "规则生成模型不可用，可重新拆解");
            return new BatchResult(out, gaps, tieredRules);
        }
        JsonNode root = parseRuleDrafts(resp);
        if (root == null) {
            log.warn("llm rule draft json failed policyId={} clause={} items={}",
                    p.getId(), clause.getClauseNo(), batch.size());
            markItemSystemError(gaps, batch, "规则生成结果无法解析为 JSON，可重新拆解");
            return new BatchResult(out, gaps, tieredRules);
        }
        JsonNode arr = root.isArray() ? root : root.path("rules");
        for (JsonNode n : arr) {
            String ruleName = n.path("name").asText("规则草稿");
            String quote = n.path("evidenceQuote").asText("");
            boolean reviewRequired = parseReviewRequired(n);
            String checkHint = parseCheckHint(n, reviewRequired);
            if (reviewRequired && checkHint == null) {
                checkHint = fallbackCheckHint(ruleName, clause);
            }
            ClauseItem item = resolveItem(batch, clause, n);
            if (item == null) {
                log.warn("llm rule item ref not matched policyId={} clause={} itemRef={}",
                        p.getId(), clause.getClauseNo(), n.path("itemRef").asText(""));
                continue;
            }
            // 字段维度定案（2026-12-14）：platform_type 拟退役，草稿先做平台谓词归位，
            // 再去重、再做字段比较形态归一；改写后统一走 dslRejectReason 全部护栏（fail-closed）。
            // 这里按原文形态拦截，不读 clause_item.role。
            JsonNode dsl = normalizeDraftDsl(n.path("dsl"), domain);
            if (containsOptionalPhrase(item.getItemText())) {
                gaps.put(item.getId(), new RuleCoverageService.GapInfo("optional_item",
                        "含「如有」等可选表述的条款项，不作为规则点",
                        List.of(), dsl.toString()));
                continue;
            }
            if (containsDirectProcedurePhrase(item.getItemText())) {
                gaps.put(item.getId(), new RuleCoverageService.GapInfo("direct_procedure",
                        "含「不得直接采用」等程序性表述的条款项，不作为规则点",
                        List.of(), dsl.toString()));
                continue;
            }
            RuleCoverageService.GapInfo unsupportedConduct = unsupportedConductFactGap(item, dsl);
            if (unsupportedConduct != null) {
                gaps.put(item.getId(), unsupportedConduct);
                continue;
            }
            if (containsOpenListPhrase(item.getItemText())) {
                gaps.put(item.getId(), new RuleCoverageService.GapInfo("open_list",
                        "该项是「其他情形/其他条款」兜底，无法穷尽，不生成规则",
                        List.of(), dsl.toString()));
                continue;
            }
            if (containsDefinitionPhrase(item.getItemText())) {
                gaps.put(item.getId(), new RuleCoverageService.GapInfo("definitional",
                        "定义性表述，不生成事实规则",
                        List.of(), dsl.toString()));
                continue;
            }
            if (pureListIntro(item.getItemText())) {
                gaps.put(item.getId(), new RuleCoverageService.GapInfo("intro",
                        "列举引导句：引出下面的列举项，本身不构成独立义务，不单独判定",
                        List.of(), dsl.toString()));
                continue;
            }
            if (item.getPredicateCode() != null && !item.getPredicateCode().isBlank()
                    && !containsDutyPhrase(item.getItemText())) {
                // 例外情形不单独生成命中规则，由引用它的违规规则联动判定。
                // 同一项里另有应当/不得时不在此拦截，留给后面的硬校验。
                gaps.put(item.getId(), new RuleCoverageService.GapInfo("permission_not_covered",
                        "合法情形/例外项：不能生成命中规则，需由谓词或分支要件覆盖",
                        List.of(), dsl.toString()));
                continue;
            }
            item = resolveGroundedItem(p, item, clause, quote, n, allItems,
                    refClausesByItem.getOrDefault(item.getId(), List.of()), gaps);
            if (item == null) continue;
            // 多种受限低阶交易方式捆绑在同一条 in 条件里时按方式拆开，各自带对应合法性字段。
            List<JsonNode> parts = splitBundledLowTradeMethods(dsl);
            if (parts == null) parts = List.of(dsl);
            int accepted = 0;
            RuleCoverageService.GapInfo failed = null;
            for (JsonNode part : parts) {
                String partName = parts.size() == 1 ? ruleName : tradeMethodRuleName(ruleName, part);
                String itemGround = companionItemGround(item, allItems);
                String reject = dslRejectReason(part, domain, partName, clause, Set.of(), itemGround);
                if (reject == null) {
                    List<Rule> tiered = tieredTermRules(p, clause, item, partName, reviewRequired, quote, domain,
                            part, batch, allItems, refClausesByItem, gaps, checkHint);
                    if (tiered != null) {
                        // 空列表 = 但书存在但分档改写失败，gap 已登记（fail-closed）
                        if (!tiered.isEmpty()) {
                            out.addAll(tiered);
                            tieredRules.addAll(tiered);
                            accepted++;
                        }
                        continue;
                    }
                    List<Rule> authorized = authorizeExceptionRules(p, clause, item, partName, reviewRequired,
                            quote, domain, part, allItems, allClauses, refClausesByItem, gaps, checkHint);
                    if (authorized != null) {
                        // 空列表 = 授权例外关联存在但改写失败，gap 已登记（fail-closed）
                        addAuthorizedRules(out, authorized);
                        if (!authorized.isEmpty()) accepted++;
                        continue;
                    }
                }
                if (reject != null) {
                    log.warn("llm rule dsl rejected policyId={} clause={} item={} reason={}",
                            p.getId(), clause.getClauseNo(), item.getItemNo(), reject);
                    // OTHER 桶先暂存：其他类档 = 同批列举档的补集，可确定性改写（2026-12-14 定案）；
                    // 改写失败时维持拒绝、落回 gap，行为与直接拒绝一致。
                    if (isOtherBucketUse(part)) {
                        otherBuckets.add(new OtherBucketDraft(partName, reviewRequired,
                                quote, clause, item, domain, part, checkHint, itemGround));
                        continue;
                    }
                    RuleCoverageService.GapInfo gap = coverage.classifyByText(item.getItemText(), allClauses);
                    if (gap == null) {
                        gap = RuleCoverageService.GapInfo.invalidDsl(
                                "生成的条件被校验拦截：" + reject, part.toString());
                    } else {
                        gap = new RuleCoverageService.GapInfo(gap.reasonCode(), gap.detail(),
                                gap.missingFields(), part.toString());
                    }
                    failed = gap;
                    continue;
                }
                Rule r = buildDraftRule(p, clause, item, partName, reviewRequired,
                        quote, domain, part);
                if (r == null) {
                    failed = RuleCoverageService.GapInfo.systemError("规则条件序列化失败，可重新拆解");
                    continue;
                }
                r.setReviewRequired(reviewRequired);
                r.setCheckHint(reviewRequired ? checkHint : null);
                out.add(r);
                accepted++;
            }
            if (accepted == 0 && failed != null) {
                gaps.put(item.getId(), failed);
            }
        }
        rewriteOtherBuckets(p, out, otherBuckets, gaps);
        if (!root.isArray()) {
            recordMissingFacts(p, domain, clause, batch, root.path("needs"), out, gaps, refClausesByItem);
        }
        return new BatchResult(out, gaps, tieredRules);
    }

    /**
     * OTHER 桶改写：其他类档 = 同条款列举档的补集。
     * 兄弟档（同条款已生成草稿）的 property_use in 列表就是条款原文列举的类别，
     * 机械变换为 not_in 后重过全部护栏；无兄弟档或改写仍被拦则维持拒绝（gap 已记，fail-closed）。
     * 纯机械变换、模型零参与，不绑定政策或条款号。
     */
    private void rewriteOtherBuckets(Policy p, List<Rule> out, List<OtherBucketDraft> otherBuckets,
                                     Map<Long, RuleCoverageService.GapInfo> gaps) {
        for (OtherBucketDraft ob : otherBuckets) {
            List<String> sibling = siblingUseList(out, ob.clause().getId());
            if (sibling == null || sibling.isEmpty()) {
                log.info("other bucket kept rejected: no sibling listed-tier draft policyId={} clause={}",
                        p.getId(), ob.clause().getClauseNo());
                continue;
            }
            JsonNode rewritten = rewriteToNotIn(ob.dsl(), sibling);
            String reason = dslRejectReason(rewritten, ob.domain(), ob.ruleName(), ob.clause(),
                    Set.of(), ob.itemGround());
            if (reason != null) {
                log.warn("other bucket rewrite rejected policyId={} clause={} reason={}",
                        p.getId(), ob.clause().getClauseNo(), reason);
                continue;
            }
            Rule r = buildDraftRule(p, ob.clause(), ob.item(), ob.ruleName(), ob.reviewRequired(),
                    ob.quote(), ob.domain(), rewritten);
            if (r == null) continue;
            r.setReviewRequired(normalizeDraftReviewRequired(ob.reviewRequired()));
            r.setCheckHint(r.getReviewRequired() ? ob.checkHint() : null);
            out.add(r);
            gaps.remove(ob.item().getId());
            log.info("other bucket rewritten to complement policyId={} clause={} item={} notIn={}",
                    p.getId(), ob.clause().getClauseNo(), ob.item().getItemNo(), sibling);
        }
    }

    /** DSL 是否把 property_use 用作 OTHER 桶（标量 OTHER 或数组包含 OTHER）。 */
    static boolean isOtherBucketUse(JsonNode dsl) {
        return scalarValueIn(dsl, "property_use", List.of("OTHER"))
                || arrayValueContains(dsl, "property_use", "OTHER");
    }

    /** 同条款已生成草稿中列举档的 property_use in 类别列表（自身不含 OTHER）；找不到返回 null。 */
    List<String> siblingUseList(List<Rule> drafts, Long clauseId) {
        for (Rule r : drafts) {
            if (r.getClauseId() == null || !r.getClauseId().equals(clauseId) || r.getDsl() == null) continue;
            try {
                JsonNode arr = om.readTree(r.getDsl());
                if (!arr.isArray()) continue;
                for (JsonNode c : arr) {
                    if (!"property_use".equals(c.path("field").asText())) continue;
                    if (!"in".equals(c.path("op").asText())) continue;
                    JsonNode v = c.path("value");
                    if (!v.isArray()) continue;
                    List<String> vals = new ArrayList<>();
                    boolean hasOther = false;
                    for (JsonNode x : v) {
                        if ("OTHER".equals(x.asText())) {
                            hasOther = true;
                            break;
                        }
                        vals.add(x.asText());
                    }
                    if (!hasOther && !vals.isEmpty()) return vals;
                }
            } catch (Exception ignore) {
                // 草稿 DSL 解析失败不阻塞兄弟查找
            }
        }
        return null;
    }

    /** 把 OTHER 桶 DSL 改写为补集：移除全部 property_use 条件，追加 not_in(同批列举类别)。 */
    JsonNode rewriteToNotIn(JsonNode dsl, List<String> sibling) {
        ArrayNode kept = om.createArrayNode();
        for (JsonNode c : dsl) {
            if ("property_use".equals(c.path("field").asText())) continue;
            kept.add(c);
        }
        ArrayNode vals = om.createArrayNode();
        sibling.forEach(vals::add);
        ObjectNode cond = kept.addObject();
        cond.put("field", "property_use");
        cond.put("op", "not_in");
        cond.set("value", vals);
        return kept;
    }

    /**
     * 放宽型但书的租期分档改写：主句裸阈值规则（如 gt 120 个月）在条款声明
     * 「可以在N年以上，但不得超过M年」形态的例外时，机械拆为两档——
     * 主档 gt N 且 lte M（例外待核查，带人工核查提示）、上限档 gt M（必然违规）。
     * 阈值 N 取自原 DSL（已过接地校验），M 从同条款 PERMISSION 例外项原文逐字解析；
     * 两档均重过全部护栏，任一失败即整组落 gap（fail-closed）。模型零参与，不绑定政策或条款号。
     *
     * @return null = 不适用分档（维持原单条规则）；空列表 = 但书存在但改写失败（gap 已登记）；
     *         非空 = 分档后的规则组（主档带 checkHint）
     */
    List<Rule> tieredTermRules(Policy p, Clause clause, ClauseItem item, String ruleName,
                               boolean reviewRequired, String quote, String domain, JsonNode dsl,
                               List<ClauseItem> batch, List<ClauseItem> allItems,
                               Map<Long, List<Clause>> refClausesByItem,
                               Map<Long, RuleCoverageService.GapInfo> gaps, String draftHint) {
        if (dsl == null || !dsl.isArray() || dsl.size() != 1) {
            return null;
        }
        JsonNode cond = dsl.get(0);
        String op = cond.path("op").asText();
        if (!"lease_term_months".equals(cond.path("field").asText())
                || !("gt".equals(op) || "gte".equals(op))
                || !cond.path("value").isNumber()) {
            return null;
        }
        int baseMonths = cond.path("value").asInt();
        if (baseMonths <= 0) {
            return null;
        }
        if (!containsAny(normalizeForMatch(clause.getContent()), "但不得超过")) {
            return null;
        }
        ClauseItem relax = relaxPermissionItem(batch, clause, allItems);
        if (relax == null) {
            gaps.putIfAbsent(item.getId(), RuleCoverageService.GapInfo.invalidDsl(
                    "条款声明了租期放宽但书，但例外项不在本批且无法定位放宽上限，需人工拆解", dsl.toString()));
            return List.of();
        }
        Integer capMonths = relaxCapMonths(relax.getItemText());
        if (capMonths == null) {
            gaps.putIfAbsent(item.getId(), RuleCoverageService.GapInfo.invalidDsl(
                    "条款声明了租期放宽但书，但无法从例外项原文解析放宽上限，需人工拆解", dsl.toString()));
            return List.of();
        }
        if (capMonths <= baseMonths) {
            // 主句阈值已不低于放宽上限，裸规则不会误报合法区间，无需分档
            return null;
        }
        String capDesc = capMonths % 12 == 0 ? (capMonths / 12) + "年" : capMonths + "个月";
        String tierName = ruleName + "（未满" + capDesc + "，例外待核查）";
        String capName = renameForCap(ruleName, baseMonths, capDesc);
        JsonNode tierDsl = om.valueToTree(List.of(
                termCond(op, baseMonths), termCond("lte", capMonths)));
        JsonNode capDsl = om.valueToTree(List.of(termCond("gt", capMonths)));
        String tierReject = dslRejectReason(tierDsl, domain, tierName, clause);
        String capReject = dslRejectReason(capDsl, domain, capName, clause);
        if (tierReject != null || capReject != null) {
            gaps.putIfAbsent(item.getId(), RuleCoverageService.GapInfo.invalidDsl(
                    "租期分档改写被护栏拦截：" + (tierReject != null ? tierReject : capReject), dsl.toString()));
            return List.of();
        }
        // 主档（未满上限，可能属例外）强制需人工复核并带核查提示；上限档（必然超限）强制确定违规且不带提示
        Rule tier = buildDraftRule(p, clause, item, tierName, true, quote, domain, tierDsl);
        Rule cap = buildDraftRule(p, clause, item, capName, false, quote, domain, capDsl);
        if (tier == null || cap == null) {
            gaps.putIfAbsent(item.getId(), RuleCoverageService.GapInfo.systemError("租期分档规则序列化失败，可重新拆解"));
            return List.of();
        }
        String tierHint = buildCheckHint(relax, refClausesByItem.get(relax.getId()), allItems);
        if ((tierHint == null || tierHint.isBlank()) && draftHint != null && !draftHint.isBlank()) {
            tierHint = draftHint;
        }
        if (tierHint == null || tierHint.isBlank()) {
            tierHint = fallbackCheckHint(tierName, clause);
        }
        tier.setReviewRequired(true);
        tier.setCheckHint(tierHint);
        cap.setReviewRequired(false);
        cap.setCheckHint(null);
        return List.of(tier, cap);
    }

    /** 租期条件（field/op/value 固定键序，与库内 DSL 形态一致）。 */
    private static Map<String, Object> termCond(String op, int value) {
        Map<String, Object> cond = new LinkedHashMap<>();
        cond.put("field", "lease_term_months");
        cond.put("op", op);
        cond.put("value", value);
        return cond;
    }

    /** 同条款里声明放宽上限的 PERMISSION 例外项：先在本批找，再退回全量条款项。 */
    private ClauseItem relaxPermissionItem(List<ClauseItem> batch, Clause clause, List<ClauseItem> allItems) {
        for (ClauseItem item : batch) {
            if (isRelaxPermission(item.getItemText())) {
                return item;
            }
        }
        for (ClauseItem item : allItems) {
            if (clause.getId().equals(item.getClauseId()) && isRelaxPermission(item.getItemText())) {
                return item;
            }
        }
        return null;
    }

    /** 从例外项原文解析放宽上限（「不得超过20年」→ 240 个月）；解析不了返回 null。 */
    Integer relaxCapMonths(String itemText) {
        Matcher m = RELAX_CAP.matcher(normalizeForMatch(itemText));
        if (!m.find()) {
            return null;
        }
        Integer years = parseCountValue(m.group(1));
        return years == null ? null : years * 12;
    }

    /** 放宽上限形态：「不得超过/不超过/不多于 …年」，数字支持阿拉伯与常见中文数词。 */
    private static final Pattern RELAX_CAP =
            Pattern.compile("(?:不得超过|不超过|不多于)([0-9]+|[零一二三四五六七八九十两]+)年");

    /** 解析阿拉伯/常见中文数词（含 十/二十/二十五/两 形态）；解析失败返回 null。 */
    private static Integer parseCountValue(String raw) {
        if (raw.matches("[0-9]+")) {
            try {
                return Integer.parseInt(raw);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        int tens = -1;
        int ones = -1;
        boolean tenSeen = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '十') {
                if (tenSeen) return null;
                tens = (tens >= 0 ? tens : 1) * 10;
                tenSeen = true;
                continue;
            }
            if (ch == '零') continue;
            Integer digit = cnDigit(ch);
            if (digit == null) return null;
            if (!tenSeen) {
                if (tens >= 0 || ones >= 0) return null;
                tens = digit;
            } else {
                if (ones >= 0) return null;
                ones = digit;
            }
        }
        int value = (tens < 0 ? 0 : tens) + (ones < 0 ? 0 : ones);
        return value > 0 ? value : null;
    }

    private static Integer cnDigit(char ch) {
        return switch (ch) {
            case '一' -> 1;
            case '两' -> 2;
            case '二' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            default -> null;
        };
    }

    /** 上限档规则名：把主句名里的原阈值年数替换为放宽上限年数；名字里没有原阈值时追加后缀。 */
    private static String renameForCap(String ruleName, int baseMonths, String capDesc) {
        if (baseMonths % 12 == 0) {
            String token = (baseMonths / 12) + "年";
            if (ruleName.contains(token)) {
                return ruleName.replaceFirst(Pattern.quote(token), capDesc);
            }
        }
        return ruleName + "（超" + capDesc + "）";
    }

    /**
     * 放宽档的人工核查提示。句式与授权例外共用，不写死承租方或租期后果；
     * 具体情形只取例外项原文和被引条款项原文。
     */
    private String buildCheckHint(ClauseItem relaxItem, List<Clause> refs, List<ClauseItem> allItems) {
        List<String> bases = new ArrayList<>();
        if (relaxItem.getItemText() != null && !relaxItem.getItemText().isBlank()) {
            bases.add(relaxItem.getItemText().trim());
        }
        if (refs != null) {
            for (Clause ref : refs) {
                String cited = citeClause(ref, allItems);
                if (!cited.isBlank()) bases.add(cited);
            }
        }
        return formatExceptionCheckHint(bases);
    }

    /** 被引条款的条款项原文拼接；无条款项时退回条款全文。项文本已自带句末标点时不再另加分号。 */
    private String refClauseItemTexts(Clause ref, List<ClauseItem> allItems) {
        StringBuilder joined = new StringBuilder();
        for (ClauseItem item : allItems) {
            if (!ref.getId().equals(item.getClauseId())) continue;
            if (item.getItemText() == null || item.getItemText().isBlank()) continue;
            appendClauseJoin(joined);
            joined.append(item.getItemText().trim());
        }
        if (joined.length() == 0) {
            return truncate(ref.getContent() == null ? "" : ref.getContent().trim(), 400);
        }
        return truncate(joined.toString(), 400);
    }

    /** 上一段已以：；。结尾时不再插入分号，避免「进行：；党政机关」「使用的；；用于」。 */
    private static void appendClauseJoin(StringBuilder sb) {
        if (sb.isEmpty()) return;
        char tail = sb.charAt(sb.length() - 1);
        if (tail == '：' || tail == ':' || tail == '；' || tail == ';'
                || tail == '。' || tail == '.' || tail == '，' || tail == ',') {
            return;
        }
        sb.append('；');
    }

    /**
     * 公开招租义务规则的例外关联改写：草稿 DSL 含 lease_method=NON_PUBLIC（未公开招租违规形态）时，
     * 若本政策存在「可以…协议方式进行/直接协议方式」型授权例外条款，则：
     * 剥离 nonpublic_lawfulness 条件（其合法枚举出自其他政策的非公开理由清单，跨政策引用属混用），
     * 改挂人工核查提示——例外清单逐字取自本政策授权例外条款项原文，引用条款（同 D-7-15 机制）一并并入。
     * 纯机械变换，模型零参与，不绑定政策或条款号。
     *
     * @return null = 不适用改写（本政策无授权例外条款或形态不符，维持原草稿）；
     *         空列表 = 关联存在但改写失败（gap 已登记，fail-closed）；
     *         非空 = 改写后的规则（唯一）
     */
    List<Rule> authorizeExceptionRules(Policy p, Clause clause, ClauseItem item, String ruleName,
                                       boolean reviewRequired, String quote, String domain, JsonNode dsl,
                                       List<ClauseItem> allItems, List<Clause> allClauses,
                                       Map<Long, List<Clause>> refClausesByItem,
                                       Map<Long, RuleCoverageService.GapInfo> gaps, String draftHint) {
        if (dsl == null || !dsl.isArray() || dsl.isEmpty()) {
            return null;
        }
        if (!hasNonPublicCondition(dsl)) {
            return null;
        }
        List<Clause> authorizeClauses = authorizeExceptionClauses(allItems, allClauses);
        if (authorizeClauses.isEmpty()) {
            return null;
        }
        List<Clause> sources = new ArrayList<>(authorizeClauses);
        for (Clause ref : refClausesByItem.getOrDefault(item.getId(), List.of())) {
            if (sources.stream().noneMatch(c -> c.getId() != null && c.getId().equals(ref.getId()))) {
                sources.add(ref);
            }
        }
        JsonNode stripped = stripField(dsl, "nonpublic_lawfulness");
        String newName = ruleName == null ? null
                : (ruleName.contains("例外待核查") ? ruleName : ruleName + "（例外待核查）");
        // 例外关联已建立（checkHint 随草稿携带）：无论是否实际发生剥离，
        // nonpublic_lawfulness 的护栏要求都由人工核查关联满足（机器判定字段或例外人工核查关联，二者其一）
        Set<String> hintCovered = Set.of("nonpublic_lawfulness");
        String reject = dslRejectReason(stripped != null ? stripped : dsl, domain, newName, clause, hintCovered,
                companionItemGround(item, allItems));
        if (reject != null) {
            gaps.putIfAbsent(item.getId(), RuleCoverageService.GapInfo.invalidDsl(
                    "公开招租例外关联改写被护栏拦截：" + reject, dsl.toString()));
            return List.of();
        }
        // 例外关联改写结果强制需人工复核（命中后需人工核查授权例外）
        Rule rule = buildDraftRule(p, clause, item, newName, true, quote, domain,
                stripped != null ? stripped : dsl);
        if (rule == null) {
            gaps.putIfAbsent(item.getId(), RuleCoverageService.GapInfo.systemError(
                    "公开招租例外关联规则序列化失败，可重新拆解"));
            return List.of();
        }
        rule.setReviewRequired(true);
        String hint = buildAuthorizeCheckHint(sources, allItems);
        if ((hint == null || hint.isBlank()) && draftHint != null && !draftHint.isBlank()) {
            hint = draftHint;
        }
        if (hint == null || hint.isBlank()) {
            hint = fallbackCheckHint(newName, clause);
        }
        rule.setCheckHint(hint);
        return List.of(rule);
    }

    /**
     * 授权例外改写后按条款项 + 条件 + 处置去重：原草稿按 UNLAWFUL/UNVERIFIED 拆成两条互斥规则，
     * 剥离 nonpublic_lawfulness 后会退化成完全相同的规则，只保留先到的一条。
     */
    static void addAuthorizedRules(List<Rule> out, List<Rule> authorized) {
        for (Rule r : authorized) {
            boolean duplicate = out.stream().anyMatch(e ->
                    Objects.equals(e.getItemId(), r.getItemId())
                            && Objects.equals(e.getDedupeKey(), r.getDedupeKey())
                            && Objects.equals(e.getReviewRequired(), r.getReviewRequired()));
            if (!duplicate) {
                out.add(r);
            }
        }
    }

    /** 模型草稿里的人工核查提示：trim + 长度限制（≤ 200 字），空返回 null。 */
    static String parseCheckHint(JsonNode n) {
        if (n == null) return null;
        String hint = n.path("checkHint").asText("").trim();
        if (hint.isEmpty()) return null;
        return hint.length() <= 200 ? hint : hint.substring(0, 200);
    }

    /**
     * 草稿命中后处置：优先 reviewRequired（布尔或 "true"/"false"）；
     * 缺失或非法时兼容旧字段 severity（黄/YELLOW → true，红/RED → false）；仍无法判断 → true。
     */
    static boolean parseReviewRequired(JsonNode n) {
        if (n != null && n.has("reviewRequired") && !n.get("reviewRequired").isNull()) {
            JsonNode value = n.get("reviewRequired");
            if (value.isBoolean()) return value.booleanValue();
            if (value.isTextual()) {
                String text = value.asText("").trim();
                if ("true".equalsIgnoreCase(text)) return true;
                if ("false".equalsIgnoreCase(text)) return false;
            }
        }
        if (n != null && n.has("severity") && !n.get("severity").isNull()) {
            String severity = n.get("severity").asText("").trim();
            if ("黄".equals(severity) || "YELLOW".equalsIgnoreCase(severity)) return true;
            if ("红".equals(severity) || "RED".equalsIgnoreCase(severity)) return false;
        }
        return true;
    }

    /** 需人工复核时解析提示；确定违规强制清空。 */
    static String parseCheckHint(JsonNode n, boolean reviewRequired) {
        if (!reviewRequired) return null;
        return parseCheckHint(n);
    }

    /** null 保守视为需人工复核；true/false 原样。 */
    static boolean normalizeDraftReviewRequired(Boolean raw) {
        return raw == null || raw;
    }

    /** 黄灯规则缺少模型 checkHint 时的默认人工复核提示（不依赖政策/条款号）。 */
    static String fallbackCheckHint(String ruleName, Clause clause) {
        String name = ruleName == null || ruleName.isBlank() ? "该规则" : ruleName;
        String ref = clause == null || clause.getClauseNo() == null || clause.getClauseNo().isBlank()
                ? "" : "（依据" + clause.getClauseNo() + "）";
        String hint = "命中本规则时需人工复核" + ref + "：请核实单据是否实际违反「" + name + "」";
        return hint.length() <= 200 ? hint : hint.substring(0, 200);
    }

    /** DSL 是否含「未公开招租」命中条件：lease_method eq NON_PUBLIC。 */
    private static boolean hasNonPublicCondition(JsonNode dsl) {
        for (JsonNode c : dsl) {
            if ("lease_method".equals(c.path("field").asText())
                    && "eq".equals(c.path("op").asText())
                    && "NON_PUBLIC".equals(c.path("value").asText())) {
                return true;
            }
        }
        return false;
    }

    /** 从 DSL 数组移除指定字段的全部条件；无该字段时返回 null（无需改写）。 */
    private JsonNode stripField(JsonNode dsl, String field) {
        boolean found = false;
        ArrayNode out = om.createArrayNode();
        for (JsonNode c : dsl) {
            if (field.equals(c.path("field").asText())) {
                found = true;
                continue;
            }
            out.add(c);
        }
        return found ? out : null;
    }

    /**
     * 授权例外条款定位：任一条款项原文命中授权形态即整条入选。
     * 形态匹配不依赖 role——同一形态在不同政策里 role 可能是 PERMISSION 也可能是 UNRESOLVED；
     * 不绑定政策或条款号。
     */
    private List<Clause> authorizeExceptionClauses(List<ClauseItem> allItems, List<Clause> allClauses) {
        Map<Long, Clause> byId = new LinkedHashMap<>();
        for (Clause c : allClauses) {
            if (c.getId() != null) byId.put(c.getId(), c);
        }
        Map<Long, Clause> hits = new LinkedHashMap<>();
        for (ClauseItem item : allItems) {
            if (item.getClauseId() == null || hits.containsKey(item.getClauseId())) continue;
            Clause c = byId.get(item.getClauseId());
            if (c != null && isAuthorizeExceptionText(item.getItemText())) {
                hits.put(c.getId(), c);
            }
        }
        return new ArrayList<>(hits.values());
    }

    /** 授权例外形态：「可以」+（「协议方式进行」|「直接协议方式」）。 */
    static boolean isAuthorizeExceptionText(String text) {
        String n = normalizeForMatch(text);
        return n.contains("可以") && (n.contains("协议方式进行") || n.contains("直接协议方式"));
    }

    /** 授权例外的人工核查提示。句式通用，放行条件只来自授权条款原文，不写死交易方式或平台。 */
    private String buildAuthorizeCheckHint(List<Clause> sources, List<ClauseItem> allItems) {
        List<String> bases = new ArrayList<>();
        for (Clause ref : sources) {
            String cited = citeClause(ref, allItems);
            if (!cited.isBlank()) bases.add(cited);
        }
        return formatExceptionCheckHint(bases);
    }

    /** 「条款号」+ 该条款项原文；没有条款号时只保留原文。 */
    private String citeClause(Clause ref, List<ClauseItem> allItems) {
        String detail = refClauseItemTexts(ref, allItems);
        if (detail.isBlank()) return "";
        String clauseNo = ref.getClauseNo() == null ? "" : ref.getClauseNo().trim();
        return clauseNo.isEmpty() ? detail : "「" + clauseNo + "」" + detail;
    }

    /**
     * 例外核查提示的通用句式：先问是否属于下列情形、符合则不构成违规，再附条款原文。
     * 不出现具体规则的核查对象或放行后果；黄灯卡片已标明待人工核查，正文不再重复。
     * 没有任何依据时返回空串，由调用方改用草稿提示或默认提示。
     */
    private static String formatExceptionCheckHint(List<String> bases) {
        StringBuilder hint = new StringBuilder("请核实本次是否属于下列例外情形。符合任一情形的，不构成违规。依据：");
        boolean any = false;
        for (String base : bases) {
            if (base == null || base.isBlank()) continue;
            if (any) appendClauseJoin(hint);
            hint.append(base.trim());
            any = true;
        }
        if (!any) return "";
        char tail = hint.charAt(hint.length() - 1);
        if (tail == '；' || tail == ';') {
            hint.setCharAt(hint.length() - 1, '。');
        } else if (tail != '。' && tail != '.') {
            hint.append('。');
        }
        return truncate(hint.toString(), 800);
    }

    /** 由 DSL 构造规则草稿；DSL 序列化失败返回 null。 */
    private Rule buildDraftRule(Policy p, Clause clause, ClauseItem item, String ruleName,
                                boolean reviewRequired, String quote, String domain, JsonNode dsl) {
        Rule r = new Rule();
        r.setName(ruleName);
        r.setReviewRequired(normalizeDraftReviewRequired(reviewRequired));
        try {
            r.setDsl(om.writeValueAsString(dsl));
        } catch (Exception e) {
            log.warn("serialize llm rule dsl failed policyId={} itemKey={}", p.getId(),
                    item.getItemKey(), e);
            return null;
        }
        r.setClauseRef(clause.getClauseNo());
        r.setClauseId(clause.getId());
        r.setItemId(item.getId());
        r.setRuleKind("FACT");
        r.setDedupeKey(dedupeKey(domain, r.getDsl()));
        r.setScenario(domain);
        r.setStatus("draft");
        r.setEnabled(true);
        r.setVersion(1L);
        r.setEvidenceQuote(quote);
        applyPolicyLayer(r, p);
        return r;
    }

    /** 规则层级与归属从所属政策继承：公共政策 PUBLIC，企业制度 COMPANY + 归属字号。 */
    private static void applyPolicyLayer(Rule rule, Policy policy) {
        String owner = policy == null ? null : policy.getOwnerCompanyKey();
        if (owner != null && !owner.isBlank()) {
            rule.setOwnerCompanyKey(owner.trim());
            rule.setTier(RuleMergeKey.COMPANY);
        } else {
            rule.setOwnerCompanyKey(null);
            rule.setTier(RuleMergeKey.PUBLIC);
        }
    }

    /** 去掉模型自作主张缀在事实后面的处理建议，避免与固定说明重复。 */
    private static String cleanFact(String raw) {
        String fact = raw == null ? "" : raw.trim();
        return fact.replaceAll("[，,。；;]\\s*(需|需由|由|建议|转)[^，,。；;]{0,12}(人工|核查|判断|确认|标注)[^，,。；;]{0,8}[。.]?\\s*$", "")
                .replaceAll("[。.]\\s*$", "").trim();
    }

    /**
     * 处理模型写在 needs 里的项：该项有规范要求，但字段指南里没有能表达它的事实字段。
     * <ul>
     *   <li>模型给出了文件种类和应当写明的内容：生成「内容核查」规则，核查时阅读文件判断。</li>
     *   <li>其他：只记一条给人看的「缺少事实」说明，不生成规则，也不新增字段。</li>
     * </ul>
     * 只保留能对应到输入条款项、且依据能在该项原文中找到的说明；已有规则草稿的项不记。
     */
    private void recordMissingFacts(Policy p, String domain, Clause clause, List<ClauseItem> batch, JsonNode needs,
                                    List<Rule> drafts, Map<Long, RuleCoverageService.GapInfo> gaps,
                                    Map<Long, List<Clause>> refClausesByItem) {
        if (needs == null || !needs.isArray()) {
            return;
        }
        Set<Long> drafted = new HashSet<>();
        for (Rule r : drafts) {
            drafted.add(r.getItemId());
        }
        int kept = 0;
        for (JsonNode n : needs) {
            ClauseItem item = resolveItem(batch, clause, n);
            if (item == null) {
                continue;
            }
            String role = item.getRole();
            String fact = cleanFact(n.path("neededFact").asText(""));
            String quote = normalizeForMatch(n.path("evidenceQuote").asText(""));
            String refGround = refClausesByItem.getOrDefault(item.getId(), List.of()).stream()
                    .map(rc -> normalizeForMatch(rc.getContent()))
                    .reduce("", String::concat);
            boolean grounded = !quote.isBlank()
                    && (normalizeForMatch(item.getItemText()).contains(quote)
                    || normalizeForMatch(clause.getContent()).contains(quote)
                    || refGround.contains(quote));
            if (drafted.contains(item.getId()) || !grounded) {
                log.info("llm need dropped policyId={} clause={} item={} role={} grounded={}",
                        p.getId(), clause.getClauseNo(), item.getItemKey(), role, grounded);
                continue;
            }
            if (fact.isEmpty() || fact.length() > MAX_FACT_CHARS) {
                log.info("llm missing fact dropped policyId={} clause={} item={} role={} factLength={}",
                        p.getId(), clause.getClauseNo(), item.getItemKey(), role, fact.length());
                continue;
            }
            gaps.putIfAbsent(item.getId(), new RuleCoverageService.GapInfo("missing_fact",
                    "缺少事实：" + fact + "，需人工核查", List.of(fact), null));
            kept++;
        }
        if (kept > 0) {
            log.info("llm needs recorded policyId={} clause={} missingFacts={}",
                    p.getId(), clause.getClauseNo(), kept);
        }
    }

    private String dedupeKey(String domain, String dsl) {
        return domain + "|" + canonicalDsl(dsl);
    }

    /** 同一条款内按条款项与处置去重；分档改写产物优先于模型同标准草稿。 */
    List<Rule> dedupeClauseDrafts(List<Rule> drafts, Set<Rule> tiered) {
        Map<String, Rule> kept = new LinkedHashMap<>();
        List<Rule> unkeyed = new ArrayList<>();
        for (Rule r : drafts) {
            if (r == null) continue;
            if (r.getClauseId() == null || r.getDedupeKey() == null || r.getDedupeKey().isBlank()) {
                unkeyed.add(r);
                continue;
            }
            String key = r.getClauseId() + "|" + r.getDedupeKey() + "|" + Boolean.TRUE.equals(r.getReviewRequired());
            Rule prior = kept.get(key);
            if (prior == null) {
                kept.put(key, r);
                continue;
            }
            boolean tieredWins = tiered.contains(r) && !tiered.contains(prior);
            if (tieredWins) {
                kept.put(key, r);
            }
            log.info("clause draft deduped clauseId={} key={} dropped={} kept={}",
                    r.getClauseId(), r.getDedupeKey(),
                    tieredWins ? prior.getName() : r.getName(),
                    tieredWins ? r.getName() : prior.getName());
        }
        List<Rule> out = new ArrayList<>(kept.values());
        out.addAll(unkeyed);
        return out;
    }

    /** 条件顺序无关的去重键：同一组条件无论谁先写，都视为重复规则；content 等附加键一并纳入。 */
    private String canonicalDsl(String dsl) {
        try {
            JsonNode arr = om.readTree(dsl);
            if (arr == null || !arr.isArray()) return dsl;
            List<String> keys = new ArrayList<>();
            for (JsonNode c : arr) {
                StringBuilder term = new StringBuilder();
                term.append(c.path("field").asText()).append('|').append(c.path("op").asText())
                        .append('|').append(c.path("value").toString());
                List<String> extraKeys = new ArrayList<>();
                c.fieldNames().forEachRemaining(key -> {
                    if (!("field".equals(key) || "op".equals(key) || "value".equals(key))) {
                        extraKeys.add(key);
                    }
                });
                extraKeys.sort(String::compareTo);
                for (String key : extraKeys) {
                    term.append('|').append(key).append('=').append(c.path(key).toString());
                }
                keys.add(term.toString());
            }
            keys.sort(String::compareTo);
            return String.join(";", keys);
        } catch (Exception e) {
            return dsl;
        }
    }

    private ClauseItem resolveItem(List<ClauseItem> batch, Clause clause, JsonNode n) {
        String ref = n.path("itemRef").asText("").trim();
        // 模型常照抄 prompt 里 "[itemKey] 原文" 的带括号形式（:856 要求"原样返回"），
        // 剥掉包裹括号再匹配，避免整条规则因键名格式被静默丢弃。
        if (ref.startsWith("[") && ref.endsWith("]")) {
            ref = ref.substring(1, ref.length() - 1).trim();
        }
        for (ClauseItem item : batch) {
            if (ref.equalsIgnoreCase(item.getItemKey())) return item;
        }
        // 模型有时会省略 itemKey 开头的政策ID前缀（如把 "1:第20条:1/i2" 返回成 "第20条:1/i2"），
        // 去掉两侧的政策ID前缀后再比对一次，避免规则因引用格式被静默丢弃。
        String refNoPolicy = stripPolicyPrefix(ref);
        for (ClauseItem item : batch) {
            if (refNoPolicy.equalsIgnoreCase(stripPolicyPrefix(item.getItemKey()))) return item;
        }
        String no = normalizeRef(n.path("itemNo").asText(""));
        if (!no.isBlank()) {
            for (ClauseItem item : batch) {
                if (no.equals(normalizeRef(item.getItemNo()))) return item;
            }
        }
        if (batch.size() == 1) return batch.get(0);
        return null;
    }

    /** 去掉 itemKey 开头的「政策ID:」前缀；无数字前缀时原样返回。 */
    private static String stripPolicyPrefix(String itemKey) {
        int colon = itemKey.indexOf(':');
        if (colon <= 0) return itemKey;
        for (int i = 0; i < colon; i++) {
            if (!Character.isDigit(itemKey.charAt(i))) return itemKey;
        }
        return itemKey.substring(colon + 1);
    }

    private ClauseItem resolveGroundedItem(Policy p, ClauseItem item, Clause clause, String quote,
                                            JsonNode n, List<ClauseItem> allItems,
                                            List<Clause> refClauses,
                                            Map<Long, RuleCoverageService.GapInfo> gaps) {
        String nq = normalizeForMatch(quote);
        if (nq.isBlank()) {
            gaps.put(item.getId(), RuleCoverageService.GapInfo.evidenceMismatch(
                    "未返回原文证据，依据无法校验", n.path("dsl").toString()));
            return null;
        }
        if (normalizeForMatch(item.getItemText()).contains(nq)
                || normalizeForMatch(clause.getContent()).contains(nq)) {
            return item;
        }
        // 引用型条款项：依据允许落在被引条款原文里（引用解析已把被引原文并入上下文）
        for (Clause ref : refClauses) {
            if (normalizeForMatch(ref.getContent()).contains(nq)) {
                return item;
            }
        }
        List<ClauseItem> hits = allItems.stream()
                .filter(x -> item.getClauseId().equals(x.getClauseId()))
                .filter(x -> normalizeForMatch(x.getItemText()).contains(nq)).toList();
        if (hits.size() == 1) {
            ClauseItem real = hits.get(0);
            log.info("rule item rebound policyId={} from={} to={}",
                    p.getId(), item.getItemKey(), real.getItemKey());
            return real;
        }
        String detail = hits.isEmpty()
                ? "模型给出的原文证据在所引条款项和全文中都找不到，依据不可信"
                : "模型给出的原文证据同时出现在 " + hits.size() + " 项中，无法确定依据";
        gaps.put(item.getId(), RuleCoverageService.GapInfo.evidenceMismatch(detail, n.path("dsl").toString()));
        log.warn("rule evidence not grounded policyId={} item={} hits={}",
                p.getId(), item.getItemKey(), hits.size());
        return null;
    }

    private void markItemSystemError(Map<Long, RuleCoverageService.GapInfo> gaps, List<ClauseItem> items,
                                     String detail) {
        for (ClauseItem item : items) {
            gaps.putIfAbsent(item.getId(), RuleCoverageService.GapInfo.systemError(detail));
        }
    }


    /** 同一响应里模型常把同一条件写两遍，先去重再校验。 */
    private JsonNode dedupeConditions(JsonNode dsl) {
        if (dsl == null || !dsl.isArray()) return dsl;
        ArrayNode out = om.createArrayNode();
        Set<String> seen = new HashSet<>();
        for (JsonNode c : dsl) {
            String key = c.path("field").asText() + "|" + c.path("op").asText() + "|" + c.path("value");
            if (seen.add(key)) out.add(c);
        }
        return out;
    }

    /**
     * 模型有时用 {@code {"field":"a","op":"gt","value":{"$ref":"b"}}} 表达字段比较。
     * 引擎只支持 lt_field/gt_field，这里统一改写成等价形式，避免对象值直接落库。
     */
    private JsonNode normalizeConditions(JsonNode dsl, String scenario) {
        if (dsl == null || !dsl.isArray()) return dsl;
        Set<String> fields = fieldsFor(scenario);
        ArrayNode out = om.createArrayNode();
        for (JsonNode c : dsl) {
            JsonNode v = c.path("value");
            String op = c.path("op").asText();
            String field = c.path("field").asText();
            if (v.isTextual() && fields.contains(v.asText())) {
                ObjectNode copy = c.deepCopy();
                if ("gt".equals(op)) {
                    copy.put("field", v.asText());
                    copy.put("op", "lt_field");
                    copy.put("value", field);
                } else if ("lt".equals(op)) {
                    copy.put("op", "lt_field");
                }
                out.add(copy);
                continue;
            }
            if (!v.isObject() || !(v.has("$ref") || v.has("field"))) {
                out.add(c);
                continue;
            }
            String ref = v.has("$ref") ? v.get("$ref").asText() : v.get("field").asText();
            ObjectNode copy = c.deepCopy();
            if ("gt".equals(op)) {
                copy.put("field", ref);
                copy.put("op", "lt_field");
                copy.put("value", field);
            } else if ("lt".equals(op)) {
                copy.put("op", "lt_field");
                copy.put("value", ref);
            }
            out.add(copy);
        }
        return out;
    }

    /** 草稿条件序列统一入口：平台谓词归位 → 去重 → 字段比较形态归一 → 去重。 */
    /**
     * 同一条规则把多种受限低阶交易方式写进 in（或混合 eq）时，按方式拆开，各自带对应合法性派生字段。
     * 未捆绑或只有一种受限方式返回 null（调用方按原 dsl 处理）。
     */
    List<JsonNode> splitBundledLowTradeMethods(JsonNode dsl) {
        if (dsl == null || !dsl.isArray()) return null;
        int tradeIdx = -1;
        Set<String> methods = new LinkedHashSet<>();
        for (int i = 0; i < dsl.size(); i++) {
            JsonNode cond = dsl.get(i);
            if (!"lease_trade_method".equals(cond.path("field").asText())) continue;
            String op = cond.path("op").asText();
            if ("eq".equals(op)) {
                String value = cond.path("value").asText();
                if (LOW_TRADE_LAWFULNESS.containsKey(value)) {
                    methods.add(value);
                    tradeIdx = i;
                }
            } else if ("in".equals(op) && cond.path("value").isArray()) {
                for (JsonNode value : cond.path("value")) {
                    if (!LOW_TRADE_LAWFULNESS.containsKey(value.asText())) continue;
                    methods.add(value.asText());
                    tradeIdx = i;
                }
            }
            if (tradeIdx >= 0) break;
        }
        if (methods.size() < 2) return null;
        List<JsonNode> lawfulness = new ArrayList<>();
        for (JsonNode cond : dsl) {
            if (LOW_TRADE_LAWFULNESS.containsValue(cond.path("field").asText())) {
                lawfulness.add(cond);
            }
        }
        List<JsonNode> parts = new ArrayList<>();
        for (String method : methods) {
            String field = LOW_TRADE_LAWFULNESS.get(method);
            ArrayNode part = om.createArrayNode();
            JsonNode own = null;
            for (int i = 0; i < dsl.size(); i++) {
                if (i == tradeIdx) continue;
                JsonNode cond = dsl.get(i);
                if (LOW_TRADE_LAWFULNESS.containsValue(cond.path("field").asText())) {
                    if (!field.equals(cond.path("field").asText())) continue;
                    own = cond;
                    continue;
                }
                part.add(cond.deepCopy());
            }
            ObjectNode trade = om.createObjectNode();
            trade.put("field", "lease_trade_method");
            trade.put("op", "eq");
            trade.put("value", method);
            part.add(trade);
            if (own != null) {
                part.add(own.deepCopy());
            } else if (lawfulness.size() == 1) {
                ObjectNode cloned = (ObjectNode) lawfulness.get(0).deepCopy();
                cloned.put("field", field);
                part.add(cloned);
            }
            parts.add(part);
        }
        return parts;
    }

    static String tradeMethodRuleName(String ruleName, JsonNode dsl) {
        String method = "";
        if (dsl != null && dsl.isArray()) {
            for (JsonNode cond : dsl) {
                if ("lease_trade_method".equals(cond.path("field").asText())
                        && "eq".equals(cond.path("op").asText())) {
                    method = cond.path("value").asText();
                    break;
                }
            }
        }
        String label = switch (method) {
            case "SINGLE_SOURCE_NEGOTIATION" -> "单一来源谈判";
            case "DIRECT_AGREEMENT" -> "直接协议";
            default -> method;
        };
        String name = ruleName == null || ruleName.isBlank() ? "规则" : ruleName;
        if (label.isBlank() || name.contains(label)) return name;
        return name + "（" + label + "）";
    }

    JsonNode normalizeDraftDsl(JsonNode raw, String scenario) {
        return normalizeConditions(
                dedupeConditions(normalizePlatformPredicates(dedupeConditions(raw))), scenario);
    }

    /**
     * 平台谓词归位（字段维度定案 2026-12-14 的机制落地，模型零参与、不绑政策或条款号）：
     * 草稿 DSL 用 platform_type=SZ_PUBLIC 表达「经公共资源交易平台公开招租」时，
     * 确定性改写为 lease_method=PUBLIC——与表单事实侧 NONE⇒NON_PUBLIC 派生互为镜像，
     * 进场合一维度统一由 lease_method 承载。
     * 其余 platform_type 形态不机器改写，由 dslRejectReason 拦截落 gap（fail-closed）：
     * 公告渠道、特殊主体第三方平台等是独立义务维度，对应字段未建，不得顺手机器改写。
     */
    JsonNode normalizePlatformPredicates(JsonNode dsl) {
        if (dsl == null || !dsl.isArray()) return dsl;
        ArrayNode out = om.createArrayNode();
        for (JsonNode c : dsl) {
            if ("platform_type".equals(c.path("field").asText())
                    && "eq".equals(c.path("op").asText())
                    && "SZ_PUBLIC".equals(c.path("value").asText())) {
                ObjectNode copy = c.deepCopy();
                copy.put("field", "lease_method");
                copy.put("value", "PUBLIC");
                out.add(copy);
                continue;
            }
            out.add(c);
        }
        return out;
    }

    /**
     * CJK 部件/兼容字符 → 规范字。政策扫描件里常见（如「部⻔」「⼈⺠」），
     * 模型输出规范字导致逐字比对失败。遇到新的部件字符时在这里补一行。
     */
    private static final Map<String, String> RADICAL_VARIANTS = Map.ofEntries(
            Map.entry("⻔", "门"), Map.entry("⻅", "见"), Map.entry("⻋", "车"),
            Map.entry("⻓", "长"), Map.entry("⻉", "贝"), Map.entry("⻢", "马"),
            Map.entry("⻦", "鸟"), Map.entry("⻚", "页"), Map.entry("⻛", "风"),
            Map.entry("⻜", "飞"), Map.entry("⻝", "食"), Map.entry("⻟", "食"),
            Map.entry("⻣", "骨"), Map.entry("⻤", "鬼"), Map.entry("⻥", "鱼"),
            Map.entry("⻧", "革"), Map.entry("⻨", "麦"), Map.entry("⻰", "龙"),
            Map.entry("⼈", "人"), Map.entry("⼊", "入"), Map.entry("⼒", "力"),
            Map.entry("⼝", "口"), Map.entry("⼭", "山"), Map.entry("⼼", "心"),
            Map.entry("⺠", "民"), Map.entry("⺟", "母"), Map.entry("⺌", "小"));

    /** 去空白、统一中英文标点、归一部件字符，用于"证据片段是否落在条款原文里"的比对。 */
    private static String normalizeForMatch(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFKC);
        for (Map.Entry<String, String> e : RADICAL_VARIANTS.entrySet()) {
            n = n.replace(e.getKey(), e.getValue());
        }
        return n.replaceAll("[\\s\\u3000]", "")
                .replace('“', '"').replace('”', '"')
                .replace('‘', '\'').replace('’', '\'')
                .replace('（', '(').replace('）', ')')
                .replace('，', ',').replace('；', ';').replace('：', ':');
    }

    private static final String[] CN_DIGITS = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};

    private static String chineseNumber(int n) {
        if (n <= 0 || n >= 100) return String.valueOf(n);
        if (n < 10) return CN_DIGITS[n];
        int tens = n / 10;
        int ones = n % 10;
        return (tens == 1 ? "十" : CN_DIGITS[tens] + "十") + (ones == 0 ? "" : CN_DIGITS[ones]);
    }

    /** 阈值必须能在条款原文里找到依据，否则说明规则挂错了法条。 */
    private static String leaseTermConflict(int months, String content) {
        String text = normalizeForMatch(content);
        Set<String> tokens = new LinkedHashSet<>();
        tokens.add(months + "个月");
        tokens.add(chineseNumber(months) + "个月");
        if (months % 12 == 0) {
            int years = months / 12;
            tokens.add(years + "年");
            tokens.add(chineseNumber(years) + "年");
        }
        for (String token : tokens) {
            if (text.contains(token)) return null;
        }
        return "阈值 " + months + " 个月在条款原文中没有依据";
    }


    /** 模型不可用/解析失败时，为这一批条款留下"系统失败"记录，避免静默丢弃。 */
    private void markSystemError(Map<Long, RuleCoverageService.GapInfo> gaps, List<Clause> clauses, String detail) {
        for (Clause c : clauses) {
            gaps.putIfAbsent(c.getId(), RuleCoverageService.GapInfo.systemError(detail));
        }
    }

    private Map<String, List<Clause>> groupByDomain(List<Clause> clauses, Map<Long, String> domains) {
        Map<String, List<Clause>> groups = new LinkedHashMap<>();
        for (Clause c : clauses) {
            String domain = domains.get(c.getId());
            if (domain == null || PolicyScenarioDetector.GENERAL.equals(domain)) {
                continue;
            }
            groups.computeIfAbsent(domain, k -> new ArrayList<>()).add(c);
        }
        return groups;
    }

    /**
     * 渲染场景字段指南。内容唯一来源是 field-guide.yml（{@link FieldGuideRegistry}），
     * Java 只管调用；改指南文案 = prompt 变更，内容哈希自动并入 prompt_version，
     * 改动须过快照测试；Java 侧 prompt 骨架变更才需要 bump RULE_PROMPT_VERSION。
     */
    void appendFieldGuide(StringBuilder sb, String scenario) {
        fieldGuideRegistry.render(sb, scenario);
    }

    Set<String> fieldsFor(String scenario) {
        return fieldGuideRegistry.fieldsFor(scenario);
    }

    boolean validateDsl(JsonNode dsl) {
        return validateDsl(dsl, "asset");
    }

    boolean validateDsl(JsonNode dsl, String scenario) {
        return dslRejectReason(dsl, scenario, null, null) == null;
    }

    /**
     * 返回拒绝原因，null 表示通过。除了字段白名单/取值域，还要拦截"恒真条件"：
     * 模型在无法表达比较时经常退化成 {@code field > 0}，发布后会命中所有单据。
     */
    String dslRejectReason(JsonNode dsl, String scenario, String ruleName, Clause clause) {
        return dslRejectReason(dsl, scenario, ruleName, clause, Set.of(), null);
    }

    /**
     * @param hintCoveredFields 例外关联改写剥离的字段：这些字段的护栏要求由草稿携带的
     *                          人工核查提示（checkHint）满足——机器判定字段或例外人工核查关联，二者其一。
     * @param itemGround        项级接地文本。groundScope=item 的护栏用它；为空时退回整段条款。
     */
    String dslRejectReason(JsonNode dsl, String scenario, String ruleName, Clause clause,
                           Set<String> hintCoveredFields, String itemGround) {
        if (dsl == null || !dsl.isArray() || dsl.isEmpty()) return "条件为空";
        String clauseText = clause == null || clause.getContent() == null ? "" : clause.getContent();
        if (containsAny(clauseText, lexiconRegistry.lexicon().getDefinitionPhrases().toArray(new String[0]))) {
            return "所引条款是定义性条款，不能作为违规判定依据";
        }
        Set<String> fields = fieldsFor(scenario);
        for (JsonNode c : dsl) {
            String field = c.path("field").asText();
            String op = c.path("op").asText();
            JsonNode v = c.path("value");
            if (!fields.contains(field)) return "字段不在场景白名单：" + field;
            if ("lt_field".equals(op)) {
                if (!fields.contains(v.asText())) return "比较字段不在场景白名单：" + v.asText();
                continue;
            }
            if (v.isTextual() && fields.contains(v.asText())) {
                return "字段间比较只能使用 lt_field";
            }
            if ("must_state".equals(op)) {
                return "must_state 已由 declaration_material 的 stated 形态取代，新规则禁止使用";
            }
            if ("declaration_material".equals(field)) {
                String materialReject = materialConditionReject(op, v, c, clauseText);
                if (materialReject != null) return materialReject;
                continue;
            }
            FieldGuide.FieldEntry def = fieldGuideRegistry.fieldDef(field);
            if ("in".equals(op) || "not_in".equals(op)) {
                if (!v.isArray()) return "in/not_in 的取值必须是数组";
                if (def != null && def.hasValues()) {
                    for (JsonNode x : v) {
                        if (!x.isTextual() || !def.getValues().contains(x.asText())) {
                            return def.getRejectLabel() + "取值非法：" + x.asText();
                        }
                    }
                }
                continue;
            }
            if (v.isContainerNode()) {
                return "条件取值必须是标量，不能是对象/数组";
            }
            // 取值域校验通用化：字段在 field-guide.yml 声明了 values 即按 values 校验 eq/neq/in/not_in，
            // 拒绝文案 {rejectLabel}取值非法：{value}（逐字保留历史文案）。新字段加枚举不再动 Java。
            if (def != null && def.hasValues() && ("eq".equals(op) || "neq".equals(op))
                    && !def.getValues().contains(v.asText())) {
                return def.getRejectLabel() + "取值非法：" + v.asText();
            }
            if (v.isNull() || v.isMissingNode()) return "条件缺少取值";
            if (isNumericField(field) && isComparison(op) && v.isNumber()) {
                if (v.asDouble() == 0d) {
                    return "阈值为 0，条件会命中所有单据（恒真）";
                }
                if (("lt".equals(op) || "lte".equals(op)) && v.asDouble() <= 0d) {
                    return "条件不可能成立：" + field + " " + op + " " + v.asDouble();
                }
                if ("lease_term_months".equals(field) && v.asInt() > 0 && clause != null) {
                    String conflict = leaseTermConflict(v.asInt(), clause.getContent());
                    if (conflict != null) return conflict;
                }
            }
            if ("resolution_no".equals(field) && "eq".equals(op) && "".equals(v.asText()) && clause != null) {
                String content = clause.getContent() == null ? "" : clause.getContent();
                if (!containsAny(content, "文号", "备案", "审批", "决议", "批复", "核准", "会议", "决策")) {
                    return "缺文号条件与所引条款无关：条款没有要求文号/审批/备案";
                }
            }
        }
        // 字段维度护栏（2026-12-14 定案）：platform_type 拟退役，规则 DSL 不得引用。
        // eq SZ_PUBLIC 已被 normalizePlatformPredicates 归位为 lease_method=PUBLIC，
        // 走到这里的一律是其它形态（neq/THIRD_PARTY/NONE），对应独立义务维度，fail-closed 落 gap。
        if (hasField(dsl, "platform_type")) {
            return "platform_type 为拟退役过渡字段，规则 DSL 不得引用；进场合一维度用 lease_method（PUBLIC/NON_PUBLIC）承载";
        }
        // entity_type 仅用于特殊主体审批义务（语义对齐 semantic-roles.yml 的 requireField: entity_type）：
        // 一般主体范围限定由政策适用范围承载（2026-12-15 定案）——主体条件依赖不稳定的抽取来源，
        // 缺失时规则会静默失效，故非特殊主体审批形状一律拦截落 gap。
        if (hasField(dsl, "entity_type") && !hasAnyField(dsl, SPECIAL_SUBJECT_APPROVAL_FIELDS)) {
            return "entity_type 仅用于特殊主体审批义务（需同时引用 investor_approval_no/supervisor_approval_no/city_approval_no），一般主体范围限定由政策适用范围承载";
        }
        if (ruleName != null) {
            String nameReject = nameRuleReject(ruleName, dsl, clauseText, hintCoveredFields);
            if (nameReject != null) return nameReject;
            String groundReject = fieldGroundReject(dsl, clauseText);
            if (groundReject != null) return groundReject;
            String companionReject = companionRuleReject(ruleName, dsl, clauseText, itemGround);
            if (companionReject != null) return companionReject;
        }
        String nameMismatch = nameThresholdMismatch(ruleName, dsl);
        if (nameMismatch != null) return nameMismatch;
        return null;
    }

    /**
     * 规则名护栏，声明在 semantic-roles.yml 的 dslNameRules。
     * 按「字段语义」触发，不绑定政策或条款号；触发链（名字 → 条款原文 → 字段/取值 → 要求字段缺失）
     * 见 {@link DslNameRule} 注释。新增或调整判定形状只改配置，不改 Java。
     * hintCoveredFields 非空时，被剥离字段的 requireField/requireAnyFields 要求视为已满足
     * （例外人工核查提示已随草稿携带，见 {@link #authorizeExceptionRules}）。
     */
    private String nameRuleReject(String ruleName, JsonNode dsl, String clauseText,
                                  Set<String> hintCoveredFields) {
        String name = normalizeForMatch(ruleName);
        String ground = normalizeForMatch(clauseText);
        for (DslNameRule g : lexiconRegistry.lexicon().getDslNameRules()) {
            if (g.getReason() == null) continue;
            if (!g.getNamePhrases().isEmpty()
                    && !containsAny(name, g.getNamePhrases().toArray(new String[0]))) continue;
            if (!g.getExcludeNamePhrases().isEmpty()
                    && containsAny(name, g.getExcludeNamePhrases().toArray(new String[0]))) continue;
            if (!g.getClausePhrases().isEmpty()
                    && !containsAny(ground, g.getClausePhrases().toArray(new String[0]))) continue;
            if (g.getField() != null && !hasField(dsl, g.getField())) continue;
            if (g.getField() == null && g.getFieldSuffix() != null && !g.getFieldSuffix().isBlank()
                    && !hasFieldSuffix(dsl, g.getFieldSuffix())) continue;
            if (!g.getForbidValues().isEmpty() || !g.getArrayContainsValues().isEmpty()) {
                boolean scalarMatch = !g.getForbidValues().isEmpty()
                        && scalarValueIn(dsl, g.getField(), g.getFieldSuffix(), g.getForbidValues(), g.getForbidOps());
                boolean arrayMatch = !g.getArrayContainsValues().isEmpty()
                        && arrayValueContains(dsl, g.getField(), g.getFieldSuffix(), g.getForbidOps(),
                        g.getArrayContainsValues().toArray(new String[0]));
                if (!scalarMatch && !arrayMatch) continue;
            }
            if (g.getRequireField() != null && (hasField(dsl, g.getRequireField())
                    || hintCoveredFields.contains(g.getRequireField()))) continue;
            if (!g.getRequireAnyFields().isEmpty() && (hasAnyField(dsl, g.getRequireAnyFields())
                    || g.getRequireAnyFields().stream().anyMatch(hintCoveredFields::contains))) continue;
            return g.getReason();
        }
        return null;
    }

    /** field 的标量取值是否等于列表中任一值。 */
    private static boolean scalarValueIn(JsonNode dsl, String field, List<String> values) {
        return scalarValueIn(dsl, field, null, values, List.of());
    }

    /** 标量取值命中：field 精确匹配或 fieldSuffix 后缀匹配；ops 非空时仅检查这些操作符。 */
    private static boolean scalarValueIn(JsonNode dsl, String field, String fieldSuffix,
                                         List<String> values, List<String> ops) {
        if (dsl == null || !dsl.isArray()) return false;
        for (JsonNode c : dsl) {
            if (!fieldMatches(c, field, fieldSuffix)) continue;
            if (ops != null && !ops.isEmpty() && !ops.contains(c.path("op").asText())) continue;
            JsonNode v = c.path("value");
            if (v.isArray() || v.isContainerNode()) continue;
            for (String value : values) {
                if (value.equals(v.asText())) return true;
            }
        }
        return false;
    }

    private static boolean fieldMatches(JsonNode condition, String field, String fieldSuffix) {
        String f = condition.path("field").asText("");
        if (field != null) return field.equals(f);
        if (fieldSuffix != null && !fieldSuffix.isBlank()) return f.endsWith(fieldSuffix);
        return false;
    }

    private static boolean hasFieldSuffix(JsonNode dsl, String fieldSuffix) {
        if (dsl == null || !dsl.isArray()) return false;
        for (JsonNode c : dsl) {
            if (c.path("field").asText("").endsWith(fieldSuffix)) return true;
        }
        return false;
    }

    /** DSL 里是否包含列表中的任一字段。 */
    private static boolean hasAnyField(JsonNode dsl, List<String> fields) {
        for (String field : fields) {
            if (hasField(dsl, field)) return true;
        }
        return false;
    }

    /**
     * 材料核对原语条件校验：op 只允许 submitted/stated，材料名与应写明内容必须逐字出自条款原文。
     * 材料名是政策原文的数据值，模型概括或编造名称（如「公共文件」）一律拦截。
     */
    private String materialConditionReject(String op, JsonNode v, JsonNode cond, String clauseText) {
        if (!"submitted".equals(op) && !"stated".equals(op)) {
            return "declaration_material 只允许 submitted/stated 操作符：" + op;
        }
        if (v.isNull() || v.isMissingNode() || v.asText("").isBlank()) {
            return "材料核对条件缺少材料名";
        }
        String ground = normalizeForMatch(clauseText);
        if (!ground.contains(normalizeForMatch(v.asText()))) {
            return "材料名必须在条款原文中逐字出现，不得概括或编造：" + v.asText();
        }
        if ("stated".equals(op)) {
            String content = cond.path("content").asText("");
            if (content.isBlank()) {
                return "stated 条件缺少 content（该材料应写明的内容）";
            }
            if (!ground.contains(normalizeForMatch(content))) {
                return "应写明的内容必须在条款原文中逐字出现：" + content;
            }
            if (!hasStatedContentCue(ground)) {
                return "条款是对合同/事项的实质条件或行为要求，不是应载明内容，不能用 declaration_material 的 stated 表达，应写进 needs";
            }
        }
        return null;
    }

    /** stated 只适用于「文件/合同应当写出某内容」的要求，原文须有应载明类用语。 */
    private static final String[] STATED_CONTENT_CUES = {
            "载明", "写明", "明确", "列明", "注明", "载有", "包括", "包含", "具备", "说明"
    };
    private static final Pattern STATED_AGREEMENT_CUE =
            Pattern.compile("(?:应当|应|须|必须|需)[^。;,]{0,8}约定");

    private static boolean hasStatedContentCue(String ground) {
        for (String cue : STATED_CONTENT_CUES) {
            if (ground.contains(cue)) return true;
        }
        return STATED_AGREEMENT_CUE.matcher(ground).find();
    }

    /**
     * 伴随要求护栏，声明在 semantic-roles.yml 的 dslCompanionRules。
     * 只有接地文本确实声明了这项要求（含接地词）时才拦截，没声明就放行。
     * groundScope=item 时接地文本是该项加引导句；否则是整段条款。没有该项文本时退回整段。
     */
    private String companionRuleReject(String ruleName, JsonNode dsl, String clauseText, String itemGround) {
        String name = normalizeForMatch(ruleName);
        for (DslCompanionRule g : lexiconRegistry.lexicon().getDslCompanionRules()) {
            if (g.getReason() == null || g.getField() == null || g.getGroundPhrases().isEmpty()) continue;
            if (!containsAny(name, g.getNamePhrases().toArray(new String[0]))) continue;
            if (!hasField(dsl, g.getField())) continue;
            if (g.getRequireField() != null && hasField(dsl, g.getRequireField())) continue;
            if (!g.getRequireConditions().isEmpty()
                    && conditionsAllMet(dsl, g.getRequireConditions())) continue;
            if (!conditionsAllMet(dsl, g.getWhenConditions())) continue;
            String source = "item".equals(g.getGroundScope()) && itemGround != null && !itemGround.isBlank()
                    ? itemGround : clauseText;
            if (!containsAny(normalizeForMatch(source), g.getGroundPhrases().toArray(new String[0]))) continue;
            return g.getReason();
        }
        return null;
    }

    /**
     * 项级接地文本：上级条款项原文 + 同一条款里它前面最近的列举引导句 + 该项原文。
     * 更早的事项即使含接地词也不算进这一项。
     */
    String companionItemGround(ClauseItem item, List<ClauseItem> allItems) {
        if (item == null || item.getItemText() == null || item.getItemText().isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        List<String> ancestors = ancestorItemTexts(item, itemsById(allItems));
        for (String ancestor : ancestors) {
            sb.append(ancestor).append('\n');
        }
        String intro = governingIntroText(item, allItems);
        if (!intro.isBlank() && !ancestors.contains(intro.trim())) {
            sb.append(intro.trim()).append('\n');
        }
        sb.append(item.getItemText().trim());
        return sb.toString();
    }

    /** 条款项 id → 条款项索引，用于按 parentId 查找父级上下文。 */
    static Map<Long, ClauseItem> itemsById(List<ClauseItem> allItems) {
        Map<Long, ClauseItem> byId = new LinkedHashMap<>();
        if (allItems != null) {
            for (ClauseItem item : allItems) {
                if (item != null && item.getId() != null) {
                    byId.putIfAbsent(item.getId(), item);
                }
            }
        }
        return byId;
    }

    /** 祖先条款项原文（由最外层到最近父项）；父级限定的业务情形/阶段/主体约束其下所有子项。 */
    static List<String> ancestorItemTexts(ClauseItem item, Map<Long, ClauseItem> byId) {
        if (item == null || item.getParentId() == null || byId == null || byId.isEmpty()) {
            return List.of();
        }
        LinkedList<String> texts = new LinkedList<>();
        Set<Long> visited = new HashSet<>();
        Long parentId = item.getParentId();
        while (parentId != null && visited.add(parentId) && visited.size() <= 8) {
            ClauseItem parent = byId.get(parentId);
            if (parent == null) {
                break;
            }
            if (parent.getItemText() != null && !parent.getItemText().isBlank()) {
                texts.addFirst(parent.getItemText().trim());
            }
            parentId = parent.getParentId();
        }
        return List.copyOf(texts);
    }

    /** 单个条款项的 prompt 片段：项头 + 上级项上下文（如有）+ 项原文。 */
    String itemPromptBlock(ClauseItem item, Clause clause, Map<Long, ClauseItem> byId) {
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(item.getItemKey()).append("] ")
                .append(clause.getClauseNo());
        if (item.getItemNo() != null && !"0".equals(item.getItemNo()) && !"全文".equals(item.getItemNo())) {
            sb.append(" ").append(item.getItemNo());
        }
        if (item.getPredicateCode() != null && !item.getPredicateCode().isBlank()) {
            sb.append(" predicate=").append(item.getPredicateCode());
        }
        sb.append("\n");
        List<String> ancestors = ancestorItemTexts(item, byId);
        if (!ancestors.isEmpty()) {
            sb.append("上级项上下文：").append(String.join(" / ", ancestors)).append("\n");
        }
        sb.append(item.getItemText()).append("\n");
        return sb.toString();
    }

    /** 同一条款内、位于该项之前、且离它最近的列举引导句。 */
    private String governingIntroText(ClauseItem item, List<ClauseItem> allItems) {
        if (item == null || allItems == null || item.getClauseId() == null) {
            return "";
        }
        int itemIndex = allItems.indexOf(item);
        ClauseItem nearest = null;
        int nearestIndex = -1;
        for (int i = 0; i < allItems.size(); i++) {
            ClauseItem candidate = allItems.get(i);
            if (candidate == null || candidate == item || candidate.getItemText() == null) continue;
            if (candidate.getId() != null && candidate.getId().equals(item.getId())) continue;
            if (!item.getClauseId().equals(candidate.getClauseId())) continue;
            if (!isBeforeItem(candidate, item, i, itemIndex)) continue;
            if (!isListIntro(candidate.getItemText())) continue;
            if (nearest == null || isBeforeItem(nearest, candidate, nearestIndex, i)) {
                nearest = candidate;
                nearestIndex = i;
            }
        }
        return nearest == null || nearest.getItemText() == null ? "" : nearest.getItemText();
    }

    /** a 是否排在 b 前面。两边都有序号时按序号，否则按列表位置。 */
    private static boolean isBeforeItem(ClauseItem a, ClauseItem b, int indexA, int indexB) {
        if (a.getSeq() != null && b.getSeq() != null) {
            return a.getSeq() < b.getSeq();
        }
        return indexA >= 0 && indexB >= 0 && indexA < indexB;
    }

    /**
     * 字段接地护栏，声明在 semantic-roles.yml 的 dslGroundRules。
     * 规则 DSL 使用某字段时，所引条款原文必须同时命中主题词与约定类接地词
     * （字段语义在条款中有出处）才放行；按条款声明自动生效/失效，不绑定政策或条款号。
     */
    private String fieldGroundReject(JsonNode dsl, String clauseText) {
        String ground = normalizeForMatch(clauseText);
        for (DslGroundRule g : lexiconRegistry.lexicon().getDslGroundRules()) {
            if (g.getReason() == null || g.getField() == null) continue;
            if (g.getTopicPhrases().isEmpty() || g.getGroundPhrases().isEmpty()) continue;
            if (!hasField(dsl, g.getField())) continue;
            if (!containsAny(ground, g.getTopicPhrases().toArray(new String[0]))
                    || !containsAny(ground, g.getGroundPhrases().toArray(new String[0]))) {
                return g.getReason();
            }
        }
        return null;
    }

    /** 特殊主体审批字段族：entity_type 谓词只有与这些字段同现才合法（特殊主体审批义务形状）。 */
    private static final List<String> SPECIAL_SUBJECT_APPROVAL_FIELDS =
            List.of("investor_approval_no", "supervisor_approval_no", "city_approval_no");

    /** DSL 里是否已包含列表中的所有条件；列表为空视为已满足。 */
    private static boolean conditionsAllMet(JsonNode dsl, List<DslCompanionRule.Condition> conditions) {
        for (DslCompanionRule.Condition c : conditions) {
            if (!hasCondition(dsl, c.getField(), c.getOp(), c.getValue())) return false;
        }
        return true;
    }

    /** 本批没带上的同条引导句，附在条款项前面，避免子项脱离「包括但不限于」的上下文。 */
    private void appendClauseIntros(StringBuilder sb, Clause clause, List<ClauseItem> batch, List<ClauseItem> allItems) {
        if (clause == null || allItems == null) {
            return;
        }
        Set<Long> inBatch = new HashSet<>();
        for (ClauseItem item : batch) {
            if (item.getId() != null) {
                inBatch.add(item.getId());
            }
        }
        StringBuilder intros = new StringBuilder();
        for (ClauseItem item : allItems) {
            if (item.getId() != null && inBatch.contains(item.getId())) {
                continue;
            }
            if (!clause.getId().equals(item.getClauseId()) || item.getItemText() == null) {
                continue;
            }
            if (!isListIntro(item.getItemText())) {
                continue;
            }
            intros.append(item.getItemText().trim()).append('\n');
        }
        if (!intros.isEmpty()) {
            sb.append("同条引导句（子项要连同这句一起判断）：\n").append(intros);
        }
    }

    /** 放宽租期上限的例外句：原文同时有「可以」和「不得超过」，不看角色名。 */
    private static boolean isRelaxPermission(String text) {
        String compact = normalizeForMatch(text);
        return compact.contains("可以") && compact.contains("不得超过");
    }

    private boolean containsOpenListPhrase(String text) {
        return containsAnyPhrase(text, lexiconRegistry.lexicon().getOpenListPhrases());
    }

    /** 与分析器一致：定义短语命中且不是「应当包括」这类要件清单。 */
    private boolean containsDefinitionPhrase(String text) {
        return containsAnyPhrase(text, lexiconRegistry.lexicon().getDefinitionPhrases())
                && !containsAnyPhrase(text, lexiconRegistry.lexicon().getConditionPhrases());
    }

    private boolean containsDutyPhrase(String text) {
        return containsAnyPhrase(text, lexiconRegistry.lexicon().getViolationPhrases())
                || containsAnyPhrase(text, lexiconRegistry.lexicon().getObligationPhrases());
    }

    /** 只引出后续列举、自身没有应当/不得的引导句。 */
    private boolean pureListIntro(String text) {
        return endsWithIntroDelim(text)
                && containsAnyPhrase(text, lexiconRegistry.lexicon().getIntroPhrases())
                && !containsDutyPhrase(text);
    }

    private boolean isListIntro(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return containsAnyPhrase(text, lexiconRegistry.lexicon().getIntroPhrases()) || endsWithIntroDelim(text);
    }

    private boolean endsWithIntroDelim(String text) {
        if (text == null) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        String endChars = lexiconRegistry.lexicon().getIntroEndChars();
        if (endChars == null || endChars.isEmpty()) {
            endChars = "：:";
        }
        char end = trimmed.charAt(trimmed.length() - 1);
        for (int i = 0; i < endChars.length(); i++) {
            if (end == endChars.charAt(i)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsAnyPhrase(String text, List<String> phrases) {
        if (text == null || text.isBlank() || phrases == null) {
            return false;
        }
        String compact = text.replaceAll("\\s+", "");
        for (String phrase : phrases) {
            if (phrase != null && !phrase.isBlank() && compact.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /** 条款项含配置的可选事项短语（如「如有」）时，不作为规则点。 */
    private boolean containsOptionalPhrase(String text) {
        if (text == null || text.isBlank() || lexiconRegistry == null) return false;
        List<String> phrases = lexiconRegistry.lexicon().getOptionalPhrases();
        if (phrases == null || phrases.isEmpty()) return false;
        String compact = text.replaceAll("\\s+", "");
        for (String p : phrases) {
            if (p != null && !p.isBlank() && compact.contains(p)) return true;
        }
        return false;
    }

    /** 条款项含「不得直接采用」等程序性表述时，不作为规则点（「直接」无法用字段表达）。 */
    static boolean containsDirectProcedurePhrase(String text) {
        if (text == null || text.isBlank()) return false;
        String compact = text.replaceAll("\\s+", "");
        for (String p : DIRECT_PROCEDURE_PHRASES) {
            if (compact.contains(p)) return true;
        }
        return false;
    }

    /** 条款项含「化整为零/分割出租/规避公开招租」等行为表述时，字段指南无对应事实字段，落 gap。 */
    static boolean containsUnsupportedConductFact(String text) {
        if (text == null || text.isBlank()) return false;
        String compact = text.replaceAll("\\s+", "");
        for (String p : UNSUPPORTED_CONDUCT_FACT_PHRASES) {
            if (compact.contains(p)) return true;
        }
        return false;
    }

    /** 含无字段可表达行为事实的条款项不生成规则，返回 missing_fact gap；否则返回 null。 */
    static RuleCoverageService.GapInfo unsupportedConductFactGap(ClauseItem item, JsonNode dsl) {
        if (item == null || !containsUnsupportedConductFact(item.getItemText())) return null;
        return new RuleCoverageService.GapInfo("missing_fact",
                "缺少事实：是否以「化整为零」等方式规避公开招租（含分割出租），字段指南无对应事实字段，需人工核查",
                List.of("是否以化整为零等方式规避公开招租（含分割出租）"),
                dsl == null ? null : dsl.toString());
    }

    private static boolean hasField(JsonNode dsl, String field) {
        if (dsl == null || !dsl.isArray()) return false;
        for (JsonNode c : dsl) {
            if (field.equals(c.path("field").asText())) return true;
        }
        return false;
    }

    private static boolean hasCondition(JsonNode dsl, String field, String op, double value) {
        if (dsl == null || !dsl.isArray()) return false;
        for (JsonNode c : dsl) {
            if (field.equals(c.path("field").asText()) && op.equals(c.path("op").asText())
                    && c.path("value").isNumber() && c.path("value").asDouble() == value) {
                return true;
            }
        }
        return false;
    }

    private static boolean arrayValueContains(JsonNode dsl, String field, String... values) {
        return arrayValueContains(dsl, field, null, List.of(), values);
    }

    private static boolean arrayValueContains(JsonNode dsl, String field, String fieldSuffix,
                                              List<String> ops, String... values) {
        if (dsl == null || !dsl.isArray()) return false;
        for (JsonNode c : dsl) {
            if (!fieldMatches(c, field, fieldSuffix)) continue;
            if (ops != null && !ops.isEmpty() && !ops.contains(c.path("op").asText())) continue;
            JsonNode v = c.path("value");
            if (!v.isArray()) continue;
            for (JsonNode x : v) {
                for (String value : values) {
                    if (value.equals(x.asText())) return true;
                }
            }
        }
        return false;
    }

    private static final Pattern NAME_PERCENT = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*%");
    private static final Pattern NAME_DURATION = Pattern.compile("(\\d+)\\s*(年|个月|日|天|个工作日)");

    /** 规则名里写了阈值（30%、10年、6个月…），条件里必须真有对应阈值，否则只是文字描述。 */
    private static String nameThresholdMismatch(String ruleName, JsonNode dsl) {
        if (ruleName == null || ruleName.isBlank()) return null;
        Set<Double> values = new HashSet<>();
        for (JsonNode c : dsl) {
            JsonNode v = c.path("value");
            if (v.isNumber()) values.add(v.asDouble());
        }
        Matcher pm = NAME_PERCENT.matcher(ruleName);
        while (pm.find()) {
            double p = Double.parseDouble(pm.group(1));
            if (!values.contains(p) && !values.contains(p / 100d)) {
                return "规则名里的 " + pm.group(1) + "% 在条件中没有对应阈值";
            }
        }
        Matcher dm = NAME_DURATION.matcher(ruleName);
        while (dm.find()) {
            double n = Double.parseDouble(dm.group(1));
            double expect = "年".equals(dm.group(2)) ? n * 12 : n;
            if (!values.contains(expect) && !values.contains(n)) {
                return "规则名里的 " + dm.group(1) + dm.group(2) + " 在条件中没有对应阈值";
            }
        }
        return null;
    }

    private static boolean isComparison(String op) {
        return "gt".equals(op) || "gte".equals(op) || "lt".equals(op) || "lte".equals(op);
    }

    private static boolean containsAny(String text, String... words) {
        for (String w : words) {
            if (text.contains(w)) return true;
        }
        return false;
    }

    /** 数值护栏字段集合由 field-guide.yml 的 thresholdGuard 派生（旧 isNumericField 硬编码已删）。 */
    private boolean isNumericField(String field) {
        return fieldGuideRegistry.isThresholdGuarded(field);
    }

    private void bindReviewScenario(Policy p, List<Rule> drafts) {
        if (drafts.isEmpty()) return;
        Set<String> seen = new HashSet<>();
        for (Rule r : drafts) {
            String scenario = r.getScenario();
            Long setId = r.getSetId();
            if (scenario == null || setId == null) continue;
            List<String> setScenarios = jdbc.queryForList(
                    "SELECT scenario FROM rule_set WHERE id = ?", String.class, setId);
            if (setScenarios.isEmpty() || setScenarios.get(0) == null || !setScenarios.get(0).equals(scenario)) {
                continue;
            }
            String key = scenario + ":" + setId;
            if (!seen.add(key)) continue;
            try {
                // 只绑同条线的审核场景：政府规则不能挂到集体场景上
                List<Long> scenarioIds = jdbc.queryForList(
                        "SELECT id FROM review_scenario WHERE doc_type = ? "
                                + "AND lease_segment IS NOT DISTINCT FROM ? ORDER BY id LIMIT 1",
                        Long.class, scenario, r.getLeaseSegment());
                if (scenarioIds.isEmpty()) continue;
                jdbc.update("INSERT INTO review_scenario_rule_set (scenario_id, set_id) VALUES (?, ?) "
                                + "ON CONFLICT (scenario_id, set_id) DO NOTHING",
                        scenarioIds.get(0), setId);
            } catch (DataAccessException e) {
                log.warn("bind review scenario skipped policyId={} scenario={} setId={} reason={}",
                        p.getId(), scenario, setId, e.getMessage());
            }
        }
    }

    private void recordRuleSource(Policy p, Rule r, String domain, String mode, String evidenceQuote) {
        Clause c = r.getClauseId() == null ? null : clauseMapper.selectById(r.getClauseId());
        if (c == null) return;
        RuleSource s = new RuleSource();
        s.setRuleId(r.getId());
        s.setPolicyId(p.getId());
        s.setPolicyTitle(p.getTitle());
        s.setClauseId(c.getId());
        s.setClauseKey(c.getClauseKey());
        s.setClauseNo(c.getClauseNo());
        s.setChapterPath(c.getPath());
        s.setDomain(domain);
        s.setPageNo(c.getPageNo());
        s.setContentHash(c.getContentHash());
        s.setQuote(truncate(c.getContent(), 4000));
        if (evidenceQuote != null && !evidenceQuote.isBlank()) {
            s.setEvidenceQuote(truncate(evidenceQuote, 4000));
            s.setEvidenceMatched(normalizeForMatch(c.getContent()).contains(normalizeForMatch(evidenceQuote)));
        }
        if (RuleReviewPolicy.requiresReview(r.getReviewRequired())
                && r.getCheckHint() != null && !r.getCheckHint().isBlank()) {
            s.setCheckHint(truncate(r.getCheckHint(), 2000));
        }
        s.setGenerationMode("deepseek".equals(mode) ? "llm" : "heuristic");
        s.setPromptVersion("deepseek".equals(mode) ? rulePromptVersion() : "heuristic-v1");
        s.setSourceFileId(p.getSourceFileId());
        if (c.getLocator() != null && !c.getLocator().isBlank()) {
            try {
                DocLocator loc = om.readValue(c.getLocator(), DocLocator.class);
                s.setPageNo(loc.page());
                s.setLineNo(loc.line());
                s.setCharStart(loc.charStart());
                s.setCharEnd(loc.charEnd());
            } catch (Exception e) {
                log.debug("rule source locator parse failed ruleId={}", r.getId(), e);
            }
        }
        ruleSourceMapper.insert(s);
    }

    private int nextRuleIndex(Long policyId) {
        String prefix = "D-" + policyId + "-";
        int max = 0;
        for (Rule r : ruleMapper.selectList(new LambdaQueryWrapper<Rule>()
                .likeRight(Rule::getCode, prefix))) {
            String code = r.getCode();
            if (code == null || !code.startsWith(prefix)) continue;
            try {
                max = Math.max(max, Integer.parseInt(code.substring(prefix.length())));
            } catch (NumberFormatException ignored) {
            }
        }
        return max + 1;
    }

    private Clause findByNo(List<Clause> clauses, String no) {
        return findByNo(clauses, no, null);
    }

    private Clause findByNo(List<Clause> clauses, String no, Map<String, Integer> seen) {
        List<Clause> matches = clauses.stream()
                .filter(c -> no != null && no.equals(c.getClauseNo()))
                .toList();
        if (matches.isEmpty()) {
            return null;
        }
        int idx = seen == null ? 0 : seen.getOrDefault(no, 0);
        if (seen != null) {
            seen.put(no, idx + 1);
        }
        return matches.get(Math.min(idx, matches.size() - 1));
    }

    private String classifyHeuristic(String s) {
        if (s.contains("不得") || s.contains("禁止")) return "forbid";
        if (s.contains("决议") || s.contains("程序") || s.contains("决策")) return "procedure";
        if (s.contains("可以") || s.contains("经批准")) return "authorize";
        return "duty";
    }

    /**
     * 并发执行 LLM 任务（虚拟线程 + 固定窗口），并按输入顺序返回结果。
     *
     * <p>按窗口 {@code llmConcurrency} 分批 {@code invokeAll}：并发压在限流阈值内，
     * 异常时该窗口内的任务也全部结束后才抛出，不会留下无人等待的在途调用。
     * 提交前显式传递 {@link UserContext} 与 MDC，否则拆解链路的
     * {@code llm_call_log.user_id} 和日志 trace 会在工作线程里丢失。
     */
    private <T> List<T> runParallel(List<Callable<T>> tasks) throws Exception {
        if (tasks == null || tasks.isEmpty()) return List.of();
        int window = Math.max(1, llmConcurrency);
        Long userId = UserContext.get();
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        List<Callable<T>> wrapped = new ArrayList<>(tasks.size());
        for (Callable<T> task : tasks) {
            wrapped.add(() -> {
                UserContext.set(userId);
                if (mdc != null) MDC.setContextMap(mdc);
                try {
                    return task.call();
                } finally {
                    UserContext.clear();
                    MDC.clear();
                }
            });
        }
        List<T> results = new ArrayList<>(tasks.size());
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int from = 0; from < wrapped.size(); from += window) {
                List<Callable<T>> wave = wrapped.subList(from, Math.min(wrapped.size(), from + window));
                for (Future<T> future : pool.invokeAll(wave)) {
                    try {
                        results.add(future.get());
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof Exception ex) throw ex;
                        throw e;
                    }
                }
            }
        }
        return results;
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
