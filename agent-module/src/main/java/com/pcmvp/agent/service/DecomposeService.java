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
import com.pcmvp.rule.service.RuleService;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
    private static final String RULE_PROMPT_VERSION = "rule-v3";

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
                            com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry lexiconRegistry) {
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
            r.setEnabled(false);
            candidates.add(r);
        }
        RuleAdmission.Result admitted = ruleGate.classify(policyId, candidates);
        for (Rule r : admitted.toInsert()) {
            ruleService.place(r);
            ruleMapper.insert(r);
            recordRuleSource(p, r, r.getScenario(), mode, r.getEvidenceQuote());
            stored.add(r);
        }
        ruleGate.save(policyId, admitted.decisions());
        Set<Long> ruleItemIds = new LinkedHashSet<>();
        for (Rule r : stored) {
            if (r.getItemId() != null) ruleItemIds.add(r.getItemId());
        }
        for (RuleAdmission.Decision decision : admitted.decisions()) {
            if ("add_basis".equals(decision.type()) && decision.itemId() != null) {
                ruleItemIds.add(decision.itemId());
            }
        }
        coverage.backfillItems(policyId, clauses, items, ruleItemIds, gaps, RULE_PROMPT_VERSION);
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

    private static final Pattern CLAUSE_P = Pattern.compile("(第[一二三四五六七八九十百零]+条)");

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
        Matcher m = CLAUSE_P.matcher(source);
        List<String> nos = new ArrayList<>();
        while (m.find()) nos.add(m.group(1));

        List<Clause> pending = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < nos.size(); i++) {
            String content = i + 1 < parts.length ? parts[i + 1].trim() : "";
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
                c.setClauseType(d.type());
                clauseMapper.updateById(c);
            }
            Obligation o = new Obligation();
            o.setClauseId(c.getId());
            o.setDescription(d.description());
            o.setDept(d.dept());
            o.setThreshold(d.threshold());
            o.setDeadline(d.deadline());
            o.setRevisedBy("ai");
            obligationMapper.insert(o);
            ControlPoint cp = new ControlPoint();
            cp.setObligationId(o.getId());
            cp.setBizStage(d.bizStage());
            cp.setCheckMode(d.checkMode());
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
    private record BatchResult(List<Rule> rules, Map<Long, RuleCoverageService.GapInfo> gaps) {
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
            gaps.putAll(result.gaps());
        }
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
                r.setSeverity(m.severity());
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
                out.add(r);
            }
        }
        return out;
    }

    /** 每批 item 数：同一批内 item 引用不容易漂移。 */
    private static final int ITEM_BATCH_SIZE = 12;
    /** 「缺事实」说明的最大长度，超过的视为模型跑题，丢弃。 */
    private static final int MAX_FACT_CHARS = 100;

    private BatchResult ruleDraftsForItems(Policy p, String domain, Clause clause, List<ClauseItem> batch,
                                           List<Clause> allClauses, List<ClauseItem> allItems) {
        Map<Long, RuleCoverageService.GapInfo> gaps = new LinkedHashMap<>();
        List<Rule> out = new ArrayList<>();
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
        StringBuilder sb = new StringBuilder();
        sb.append("以下是").append(clause.getClauseNo()).append("的条款项，业务域 ").append(domain)
                .append("，本批共 ").append(batch.size()).append(" 项。\n");
        sb.append("请仅对可量化判定的项生成规则 DSL 草稿，输出一个 JSON 对象：{\"rules\":[规则],\"needs\":[缺事实说明]}，没有内容时给空数组。\n");
        sb.append("rules 的每项：\n");
        sb.append("{\"itemRef\":\"<itemKey>\",\"name\":\"规则名\",\"severity\":\"红|黄|蓝\",");
        sb.append("\"evidenceQuote\":\"逐字摘自该项原文的依据片段\",");
        sb.append("\"dsl\":[{\"field\":\"字段名\",\"op\":\"eq|neq|gt|gte|lt|lte|in|lt_field\",\"value\":值}]}\n");
        sb.append("字段与取值域（value 必须严格取下列枚举值，禁止自造取值）：\n");
        appendFieldGuide(sb, domain);
        sb.append("needs 的每项：{\"itemRef\":\"<itemKey>\",\"neededFact\":\"判定该项所必需、但字段指南里没有的事实，写成一句可用「是/否」回答的话，例如：该文件是否写明了本项要求的内容\",");
        sb.append("\"severity\":\"红|黄|蓝\",\"evidenceQuote\":\"逐字摘自该项原文的依据片段\"}\n");
        sb.append("【应提交材料类条款的统一表达】\n");
        sb.append("条款要求单位提交、提供、附上、出具某份材料/文件/报告/证明/意见/方案/批文/承诺函时，");
        sb.append("不要用其他字段表达，也不要自造字段，统一按下面两种形态生成规则：\n");
        sb.append("1. 要求提交该材料：dsl 写 [{\"field\":\"declaration_material\",\"op\":\"submitted\",\"value\":\"<材料名>\"}]。");
        sb.append("材料名逐字摘自该项原文；原文没有明确名称时照抄原文指称（如「主管部门或财政部门要求的其他材料」），不得概括、不得编造。\n");
        sb.append("2. 要求该材料写明某些内容：dsl 写 [{\"field\":\"declaration_material\",\"op\":\"stated\",\"value\":\"<材料名>\",\"content\":\"<应写明的内容>\"}]。");
        sb.append("content 逐字摘自该项原文；同一材料的多项内容拆成多条规则，一条 content 一条。\n");
        sb.append("3. 提交带有条件时（如「公开招租的，提供底价依据」「属事业单位办公用房的，应附…意见」），");
        sb.append("把条件用既有字段写在 dsl 前部，value 仍只填材料本身。\n");
        sb.append("4. value 和 content 都必须能在该项原文中逐字找到，找不到的写法会被校验拦截。\n");
        sb.append("5. 材料类规则禁止使用 must_state；材料名永远写进 value，禁止自造「XX材料是否提交」之类的新字段。\n");
        sb.append("除上面「应提交材料」的形态外，字段指南里没有能表达某项的字段时，不要硬套含义相近的字段，也不要自造字段名，把该项写进 needs。\n");
        sb.append("同一项不能同时出现在 rules 和 needs；needs 只针对 role=VIOLATION/OBLIGATION/CONDITION 的项。\n");
        sb.append("字段指南里有能表达该项的字段时（哪怕只覆盖该项的一部分内容），必须生成规则，不要写进 needs；");
        sb.append("needs 只用于字段指南里完全没有对应字段的项。\n");
        sb.append("neededFact 只写事实本身，不要附带处理建议（如「需人工核查」）。\n");
        sb.append("【关键】规则 DSL 描述的是「违规命中条件」——规则命中即预警。\n");
        sb.append("role=PERMISSION 是合法情形/例外，绝不能生成命中规则；role=DEFINITION/OPEN_LIST/PROCEDURE 也不要生成事实规则。\n");
        sb.append("role=VIOLATION/OBLIGATION/CONDITION 才允许生成规则。\n");
        sb.append("阈值不能写 0（例如 monthly_rent>0 会命中所有单据）；字段间比较必须用 lt_field。\n");
        sb.append("itemRef 必须原样返回输入中的值；evidenceQuote 必须逐字摘自该项，不得跨项拼接；");
        sb.append("阈值必须能在该项原文中找到（例如 120 个月需要原文出现 10 年）。只输出 JSON，不要其他文字。\n条款项：\n");
        for (ClauseItem item : batch) {
            sb.append('[').append(item.getItemKey()).append("] ")
                    .append(clause.getClauseNo());
            if (item.getItemNo() != null && !"0".equals(item.getItemNo()) && !"全文".equals(item.getItemNo())) {
                sb.append(" ").append(item.getItemNo());
            }
            sb.append(" role=").append(item.getRole()).append("\n")
                    .append(item.getItemText()).append("\n");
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
            return new BatchResult(out, gaps);
        }
        JsonNode root = parseRuleDrafts(resp);
        if (root == null) {
            log.warn("llm rule draft json failed policyId={} clause={} items={}",
                    p.getId(), clause.getClauseNo(), batch.size());
            markItemSystemError(gaps, batch, "规则生成结果无法解析为 JSON，可重新拆解");
            return new BatchResult(out, gaps);
        }
        JsonNode arr = root.isArray() ? root : root.path("rules");
        for (JsonNode n : arr) {
            String ruleName = n.path("name").asText("规则草稿");
            String quote = n.path("evidenceQuote").asText("");
            ClauseItem item = resolveItem(batch, clause, n);
            if (item == null) {
                log.warn("llm rule item ref not matched policyId={} clause={} itemRef={}",
                        p.getId(), clause.getClauseNo(), n.path("itemRef").asText(""));
                continue;
            }
            String role = item.getRole();
            JsonNode dsl = normalizeConditions(dedupeConditions(n.path("dsl")), domain);
            if (ClauseItem.PERMISSION.equals(role)) {
                gaps.put(item.getId(), new RuleCoverageService.GapInfo("permission_not_covered",
                        "合法情形/例外项：不能生成命中规则，需由谓词或分支要件覆盖",
                        List.of(), dsl.toString()));
                continue;
            }
            if (ClauseItem.DEFINITION.equals(role) || ClauseItem.OPEN_LIST.equals(role)) {
                gaps.put(item.getId(), new RuleCoverageService.GapInfo(
                        ClauseItem.DEFINITION.equals(role) ? "definitional" : "open_list",
                        "该项角色为 " + role + "，不适合生成事实规则",
                        List.of(), dsl.toString()));
                continue;
            }
            if (ClauseItem.PROCEDURE.equals(role)) {
                boolean approval = hasField(dsl, "supervisor_approval_no")
                        || hasField(dsl, "fiscal_filing_no")
                        || hasField(dsl, "investor_approval_no")
                        || hasField(dsl, "city_approval_no");
                if (!approval) {
                    gaps.put(item.getId(), new RuleCoverageService.GapInfo("procedure",
                            "程序性条款项：没有对应的审批/备案事实字段，建议转核查清单",
                            List.of(), dsl.toString()));
                    continue;
                }
            }
            item = resolveGroundedItem(p, item, clause, quote, n, allItems,
                    refClausesByItem.getOrDefault(item.getId(), List.of()), gaps);
            if (item == null) continue;
            String reject = dslRejectReason(dsl, domain, ruleName, clause);
            if (reject != null) {
                log.warn("llm rule dsl rejected policyId={} clause={} item={} reason={}",
                        p.getId(), clause.getClauseNo(), item.getItemNo(), reject);
                RuleCoverageService.GapInfo gap = coverage.classifyByText(item.getItemText(), allClauses);
                if (gap == null) {
                    gap = RuleCoverageService.GapInfo.invalidDsl(
                            "生成的条件被校验拦截：" + reject, dsl.toString());
                } else {
                    gap = new RuleCoverageService.GapInfo(gap.reasonCode(), gap.detail(),
                            gap.missingFields(), dsl.toString());
                }
                gaps.put(item.getId(), gap);
                continue;
            }
            Rule r = new Rule();
            r.setName(ruleName);
            r.setSeverity(n.path("severity").asText("黄"));
            try {
                r.setDsl(om.writeValueAsString(dsl));
            } catch (Exception e) {
                log.warn("serialize llm rule dsl failed policyId={} itemKey={}", p.getId(),
                        item.getItemKey(), e);
                gaps.put(item.getId(), RuleCoverageService.GapInfo.systemError("规则条件序列化失败，可重新拆解"));
                continue;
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
            out.add(r);
        }
        if (!root.isArray()) {
            recordMissingFacts(p, domain, clause, batch, root.path("needs"), out, gaps, refClausesByItem);
        }
        return new BatchResult(out, gaps);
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
            boolean normative = ClauseItem.VIOLATION.equals(role) || ClauseItem.OBLIGATION.equals(role)
                    || ClauseItem.CONDITION.equals(role);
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
            if (!normative) {
                log.info("llm need dropped policyId={} clause={} item={} role={} reason=non-normative",
                        p.getId(), clause.getClauseNo(), item.getItemKey(), role);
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

    /** 条件顺序无关的去重键：同一组条件无论谁先写，都视为重复规则。 */
    private String canonicalDsl(String dsl) {
        try {
            JsonNode arr = om.readTree(dsl);
            if (arr == null || !arr.isArray()) return dsl;
            List<String> keys = new ArrayList<>();
            for (JsonNode c : arr) {
                keys.add(c.path("field").asText() + "|" + c.path("op").asText()
                        + "|" + c.path("value").toString());
            }
            keys.sort(String::compareTo);
            return String.join(";", keys);
        } catch (Exception e) {
            return dsl;
        }
    }

    private ClauseItem resolveItem(List<ClauseItem> batch, Clause clause, JsonNode n) {
        String ref = n.path("itemRef").asText("");
        for (ClauseItem item : batch) {
            if (ref.equalsIgnoreCase(item.getItemKey())) return item;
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

    private void appendFieldGuide(StringBuilder sb, String scenario) {
        String materialPrimitive =
                "- declaration_material：申报材料核对区数据行，材料名写进 value 而不是字段名。op 只能用 submitted";
        if ("lease".equals(scenario)) {
            sb.append(materialPrimitive)
                    .append("（该材料未提交时命中）或 stated（材料未写明 content 指定内容时命中，需同时给 content）\n");
            sb.append("- lease_method：字符串，招租方式，只能取「PUBLIC」或「NON_PUBLIC」；");
            sb.append("- nonpublic_reason：字符串，非公开理由，只能取 R1(公益/国计民生)、R2(同层级)、R3(下属单位)、R4(6个月以内)、R5(涉密)、R6(政府同意)、UNSPECIFIED\n");
            sb.append("- nonpublic_support：字符串，非公开证明材料，取 COMPLETE 或 MISSING\n");
            sb.append("- nonpublic_lawfulness：字符串，派生结论，取 LAWFUL/UNLAWFUL/UNVERIFIED；判断非公开是否合法时优先用它；")
                    .append("命中条件用到 lease_method 且规则名含「公开招租/非公开」时，必须同时加 nonpublic_lawfulness 条件")
                    .append("（非公开可能属于法定例外，只看招租方式会误报）\n");
            sb.append("- entity_type：字符串，取 GENERAL(普通行政事业单位)/INST_PUBLIC(非参公事业单位)/UNHOOKED(未脱钩经营实体)/INST_ENTERPRISE(事业单位出资企业)\n");
            sb.append("- lease_term_months：数值，租赁期限（月）。5 年填 60，10 年填 120\n");
            sb.append("- extension_months：数值，原合同延续执行期限（月）\n");
            sb.append("- monthly_rent：数值，月租金（万元/月）\n");
            sb.append("- appraised_rent：数值，评估租金/评估价（万元/月）\n");
            sb.append("- deposit_amount：数值，押金/履约保证金（万元）\n");
            sb.append("- rent_arrears：数值，拖欠租金金额（万元）\n");
            sb.append("- rent_adjust_clause：布尔，合同是否约定每年调整租金\n");
            sb.append("- sublease_clause：布尔，合同是否明确不得转租\n");
            sb.append("- supervisor_approval_no：字符串，主管部门批复/审批文号，空串表示缺失\n");
            sb.append("- fiscal_filing_no：字符串，财政部门备案号，空串表示缺失\n");
            sb.append("- investor_approval_no：字符串，出资单位/指定管理人审批文号，空串表示缺失\n");
            sb.append("- city_approval_no：字符串，市政府/区政府同意文号，空串表示缺失\n");
            sb.append("- lease_area_sqm：数值，建筑面积（㎡）\n");
            sb.append("- annual_rent：数值，年租金（万元）\n");
            sb.append("- property_status：字符串，NORMAL/SEIZED/DANGEROUS/DISPUTE/COOWNER_REFUSED/OFFICE\n");
            sb.append("- funding_source：字符串，FISCAL_RENTED(财政资金租入)/FINANCE_LEASE(融资租入)/OWN/OTHER\n");
            sb.append("- coowner_consent：布尔，共有人是否同意\n");
            sb.append("- property_use：字符串，OFFICE/COMMERCIAL/RESIDENTIAL/OTHER\n");
            sb.append("- platform_type：字符串，SZ_PUBLIC/THIRD_PARTY/NONE\n");
            sb.append("- bid_base_type：字符串，GUIDE(指导价)/APPRAISAL(评估底价)/LAST_CONTRACT(上一轮合同)\n");
            sb.append("- appraisal_filing_no：字符串，评估报告备案号\n");
            sb.append("- bidder_count：数值，报名人数\n");
            sb.append("- public_notice_days：数值，公示天数\n");
            sb.append("- original_base_rent：数值，原招租底价（万元/月）\n");
            sb.append("- price_cut_ratio：数值，单次降价幅度（0.10 表示 10%）\n");
            sb.append("- cumulative_price_cut：数值，累计降价幅度\n");
            sb.append("- price_below_explanation：布尔，低于评估价是否有书面说明\n");
            sb.append("- decision_meeting：字符串，PARTY_GROUP(党组会)/OFFICE_MEETING(办公会)/OTHER\n");
            sb.append("- sublease_occurred：布尔，是否实际发生转租\n");
            sb.append("- public_welfare_terms：布尔，合同是否量化公益内容/考核条款\n");
            sb.append("- annual_filing_no：字符串，公益考核年度备案号\n");
            sb.append("- contract_end_date：字符串，合同到期日（yyyy-MM-dd）\n");
            sb.append("- days_to_expiry：数值，距到期天数\n");
            sb.append("- special_case_note：布尔，租期超过5年是否有特殊情况说明\n");
            sb.append("- internal_decision_no：字符串，特殊主体内部决策文号\n");
            sb.append("- change_type：字符串，AREA/PRICE/TERM/OTHER\n");
            sb.append("- reapproval_no：字符串，变更重新审批号\n");
            sb.append("- internal_decision_done：字符串，出租前内部决策是否履行，取 DONE/NOT_DONE/UNKNOWN\n");
            sb.append("- ownership_proof_type：字符串，权属材料类型，取 CERT(权证)/COMMITMENT(承诺函)/NONE(都没有)\n");
            sb.append("- office_affairs_opinion_no：字符串，事业单位办公用房出租的机关事务管理部门意见文号，空串表示缺失\n");
            sb.append("- qualification_conditions：布尔，是否对承租方设置资格条件\n");
            sb.append("- legal_review_no：字符串，资格条件的法制机构意见文号，空串表示缺失\n");
            sb.append("- property_coowned：布尔，物业是否为共有产权；共有人同意规则需先满足该条件\n");
            sb.append("- nonpublic_tenant_proof：布尔，非公开招租是否提供意向承租方主体证明（法人证明/营业执照/身份证复印件）\n");
            sb.append("- nonpublic_intent_agreement：布尔，非公开招租是否提供意向协议\n");
            sb.append("示例：{\"itemRef\":\"<itemKey>\",\"name\":\"规则名\",\"severity\":\"黄\",\"evidenceQuote\":\"逐字摘自该项原文的依据片段\",");
            sb.append("\"dsl\":[{\"field\":\"字段名\",\"op\":\"eq\",\"value\":\"取值\"}]}\n\n");
            return;
        }
        if ("guarantee".equals(scenario)) {
            sb.append(materialPrimitive)
                    .append("（该材料未提交时命中）或 stated（材料未写明 content 指定内容时命中，需同时给 content）\n");
            sb.append("- balance_ratio：数值，担保余额占净资产比例（如 0.5）\n");
            sb.append("- guarantee_amount：数值，担保金额（万元）\n");
            sb.append("- guaranteeee_rating：字符串，被担保方评级\n");
            sb.append("- counter_guarantee：布尔，是否落实反担保\n");
            sb.append("- is_holding_sub：布尔，是否控股子企业\n");
            sb.append("- resolution_no：字符串，决议文号，空串表示缺失\n");
            sb.append("- exemption：布尔\n\n");
            return;
        }
        sb.append(materialPrimitive)
                .append("（该材料未提交时命中）或 stated（材料未写明 content 指定内容时命中，需同时给 content）\n");
        sb.append("- disposal_mode：字符串枚举，只能取「进场挂牌转让」或「非公开协议转让」\n");
        sb.append("- exemption：布尔\n");
        sb.append("- book_value/appraised_value/listing_price/deal_price：数值（万元）\n");
        sb.append("- resolution_no：字符串，空串表示缺失\n");
        sb.append("- days_since_assessment：数值（天数）\n");
        sb.append("- deal_discount：数值（成交价/挂牌价比值，如 0.9）\n");
        sb.append("示例：{\"clauseRef\":\"C1\",\"name\":\"非公开协议转让未经审批\",\"severity\":\"红\",");
        sb.append("\"evidenceQuote\":\"应当进场公开转让\",");
        sb.append("\"dsl\":[{\"field\":\"disposal_mode\",\"op\":\"eq\",\"value\":\"非公开协议转让\"},");
        sb.append("{\"field\":\"exemption\",\"op\":\"eq\",\"value\":false}]}\n\n");
    }

    List<Rule> ruleDraftsHeuristic(Policy p, List<Clause> clauses, Map<Long, String> domains) {
        Map<String, List<Clause>> groups = groupByDomain(clauses, domains);
        List<Rule> out = new ArrayList<>();
        for (Map.Entry<String, List<Clause>> entry : groups.entrySet()) {
            switch (entry.getKey()) {
                case "lease" -> out.addAll(leaseRuleDraftsHeuristic(p, entry.getValue()));
                case "guarantee" -> out.addAll(guaranteeRuleDraftsHeuristic(p, entry.getValue()));
                case "asset" -> out.addAll(assetRuleDraftsHeuristic(p, entry.getValue()));
                default -> {
                    // general 不生成可量化规则
                }
            }
        }
        return out;
    }

    private List<Rule> assetRuleDraftsHeuristic(Policy p, List<Clause> clauses) {
        List<Rule> out = new ArrayList<>();
        int i = nextRuleIndex(p.getId());
        for (Clause c : clauses) {
            String s = c.getContent();
            Rule r = null;
            if (s.contains("进场") && s.contains("账面价值")) {
                Matcher m = Pattern.compile("账面价值(达到|超过)?(\\d+)万").matcher(s);
                long amount = m.find() ? Long.parseLong(m.group(2)) : 50;
                r = draft(p, c, "D-" + p.getId() + "-" + i, "应进场未进场", "红",
                        List.of(Map.of("field", "disposal_mode", "op", "eq", "value", "非公开协议转让"),
                                Map.of("field", "exemption", "op", "eq", "value", false),
                                Map.of("field", "book_value", "op", "gte", "value", amount)));
            } else if (s.contains("评估") && (s.contains("有效期") || s.contains("1年"))) {
                r = draft(p, c, "D-" + p.getId() + "-" + i, "评估报告超有效期", "红",
                        List.of(Map.of("field", "days_since_assessment", "op", "gt", "value", 365)));
            } else if (s.contains("挂牌价") && s.contains("评估结果")) {
                r = draft(p, c, "D-" + p.getId() + "-" + i, "挂牌价低于评估结果", "红",
                        List.of(Map.of("field", "listing_price", "op", "lt_field", "value", "appraised_value")));
            } else if (s.contains("决议")) {
                r = draft(p, c, "D-" + p.getId() + "-" + i, "决策程序要件缺失", "黄",
                        List.of(Map.of("field", "resolution_no", "op", "eq", "value", "")));
            } else if (s.contains("成交") && s.contains("90%")) {
                r = draft(p, c, "D-" + p.getId() + "-" + i, "成交价显著低于挂牌价", "黄",
                        List.of(Map.of("field", "deal_discount", "op", "lt", "value", 0.9)));
            }
            if (r != null) {
                out.add(r);
                i++;
            }
        }
        return out;
    }

    private List<Rule> leaseRuleDraftsHeuristic(Policy p, List<Clause> clauses) {
        List<Rule> out = new ArrayList<>();
        int i = nextRuleIndex(p.getId());
        for (Clause c : clauses) {
            String s = c.getContent();
            String code = "D-" + p.getId() + "-" + i;
            Rule r = null;
            if ((s.contains("租赁期限") || s.contains("租期"))
                    && (s.contains("5 年") || s.contains("5年") || s.contains("五年"))) {
                r = draft(p, c, code, "租赁期限超五年未经批准", "黄",
                        List.of(Map.of("field", "lease_term_months", "op", "gt", "value", 60)));
            } else if (s.contains("拖欠租金") || s.contains("欠租")) {
                r = draft(p, c, code, "拖欠租金超过押金", "黄",
                        List.of(Map.of("field", "deposit_amount", "op", "lt_field", "value", "rent_arrears")));
            } else if (s.contains("不得低于") && (s.contains("市场参考") || s.contains("评估"))) {
                r = draft(p, c, code, "租金低于评估价", "黄",
                        List.of(Map.of("field", "monthly_rent", "op", "lt_field", "value", "appraised_rent")));
            } else if ((s.contains("未经") && (s.contains("审批") || s.contains("备案")))
                    && (s.contains("出租") || s.contains("对外出租"))) {
                r = draft(p, c, code, "未经审批或备案擅自出租", "红",
                        List.of(Map.of("field", "supervisor_approval_no", "op", "eq", "value", ""),
                                Map.of("field", "fiscal_filing_no", "op", "eq", "value", "")));
            }
            if (r != null) {
                out.add(r);
                i++;
            }
        }
        return out;
    }

    private List<Rule> guaranteeRuleDraftsHeuristic(Policy p, List<Clause> clauses) {
        List<Rule> out = new ArrayList<>();
        int i = nextRuleIndex(p.getId());
        for (Clause c : clauses) {
            String s = c.getContent();
            String code = "D-" + p.getId() + "-" + i;
            Rule r = null;
            if (s.contains("反担保") && (s.contains("不得") || s.contains("未"))) {
                r = draft(p, c, code, "未落实反担保", "黄",
                        List.of(Map.of("field", "counter_guarantee", "op", "eq", "value", false)));
            } else if (s.contains("决议")) {
                r = draft(p, c, code, "决策程序要件缺失", "黄",
                        List.of(Map.of("field", "resolution_no", "op", "eq", "value", "")));
            } else if (s.contains("担保余额") && s.contains("净资产")) {
                Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*%").matcher(s);
                if (m.find()) {
                    double ratio = Double.parseDouble(m.group(1)) / 100d;
                    r = draft(p, c, code, "担保余额占净资产比例超限", "红",
                            List.of(Map.of("field", "balance_ratio", "op", "gt", "value", ratio)));
                }
            }
            if (r != null) {
                out.add(r);
                i++;
            }
        }
        return out;
    }

    private static final Set<String> ASSET_FIELDS = Set.of(
            "declaration_material",
            "disposal_mode", "exemption", "book_value", "appraised_value", "listing_price",
            "deal_price", "resolution_no", "days_since_assessment", "deal_discount");
    private static final Set<String> GUARANTEE_FIELDS = Set.of(
            "declaration_material",
            "balance_ratio", "guarantee_amount", "guaranteeee_rating", "counter_guarantee",
            "is_holding_sub", "resolution_no", "exemption");
    private static final Set<String> LEASE_FIELDS = Set.of(
            "declaration_material",
            "lease_method", "nonpublic_reason", "nonpublic_support", "nonpublic_lawfulness", "entity_type",
            "lease_term_months", "extension_months", "monthly_rent", "appraised_rent",
            "deposit_amount", "rent_arrears", "rent_adjust_clause", "sublease_clause",
            "sublease_occurred", "supervisor_approval_no", "fiscal_filing_no", "investor_approval_no",
            "city_approval_no", "lease_area_sqm", "annual_rent", "exemption",
            "property_status", "funding_source", "coowner_consent", "property_use",
            "platform_type", "trade_record_no", "bid_base_type", "appraisal_filing_no", "plan_filing_no",
            "bidder_count", "public_notice_days", "original_base_rent", "price_cut_ratio",
            "cumulative_price_cut", "price_below_explanation", "decision_meeting",
            "public_welfare_terms", "annual_filing_no", "change_type", "reapproval_no",
            "contract_end_date", "days_to_expiry", "internal_decision_no", "special_case_note",
            "force_majeure_clause", "contract_type", "bears_operating_risk", "revenue_mode",
            "property_type", "tenant_type", "is_supporting_commercial", "policy_program",
            "approval_date", "contract_signed_date", "upload_date", "welfare_assessment_result",
            "internal_decision_done", "ownership_proof_type", "office_affairs_opinion_no",
            "qualification_conditions", "legal_review_no",
            "property_coowned", "nonpublic_tenant_proof", "nonpublic_intent_agreement");
    private static final Set<String> ALL_FIELDS = allFields();
    private static final Set<String> DISPOSAL_MODES = Set.of("进场挂牌转让", "非公开协议转让");
    private static final Set<String> PRICING_MODES = Set.of("COMPETITIVE", "NEGOTIATED");
    private static final Set<String> LEASE_METHODS = Set.of("PUBLIC", "NON_PUBLIC");
    private static final Set<String> LAWFULNESS = Set.of("LAWFUL", "UNLAWFUL", "UNVERIFIED");

    private static Set<String> allFields() {
        Set<String> all = new LinkedHashSet<>();
        all.addAll(ASSET_FIELDS);
        all.addAll(GUARANTEE_FIELDS);
        all.addAll(LEASE_FIELDS);
        return Set.copyOf(all);
    }

    private static Set<String> fieldsFor(String scenario) {
        if ("lease".equals(scenario)) return LEASE_FIELDS;
        if ("guarantee".equals(scenario)) return GUARANTEE_FIELDS;
        if ("asset".equals(scenario)) return ASSET_FIELDS;
        return ALL_FIELDS;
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
            boolean usesMarketRef = "market_rent_ref".equals(field)
                    || ("lt_field".equals(op) && "market_rent_ref".equals(v.asText()));
            if (usesMarketRef && containsAny(clauseText, "评估价", "评估价格")) {
                return "条款要求对比评估价，但事实字段只有市场参考租金（缺 appraised_rent）";
            }
            if ("lt_field".equals(op)) {
                if (!fields.contains(v.asText())) return "比较字段不在场景白名单：" + v.asText();
                continue;
            }
            if (v.isTextual() && fields.contains(v.asText())) {
                return "字段间比较只能使用 lt_field";
            }
            if ("in".equals(op) || "not_in".equals(op)) {
                if (!v.isArray()) return "in/not_in 的取值必须是数组";
                continue;
            }
            if (v.isContainerNode()) {
                return "条件取值必须是标量，不能是对象/数组";
            }
            if ("disposal_mode".equals(field) && ("eq".equals(op) || "neq".equals(op))) {
                if (!DISPOSAL_MODES.contains(v.asText())) return "处置方式取值非法：" + v.asText();
            }
            if ("pricing_mode".equals(field) && ("eq".equals(op) || "neq".equals(op))) {
                if (!PRICING_MODES.contains(v.asText())) return "定价方式取值非法：" + v.asText();
            }
            if ("lease_method".equals(field) && ("eq".equals(op) || "neq".equals(op))) {
                if (!LEASE_METHODS.contains(v.asText())) return "招租方式取值非法：" + v.asText();
            }
            if ("nonpublic_lawfulness".equals(field) && ("eq".equals(op) || "neq".equals(op))) {
                if (!LAWFULNESS.contains(v.asText())) return "非公开合法性取值非法：" + v.asText();
            }
            if ("nonpublic_reason".equals(field) && ("eq".equals(op) || "neq".equals(op))) {
                if (!Set.of("R1", "R2", "R3", "R4", "R5", "R6", "UNSPECIFIED").contains(v.asText())) {
                    return "非公开理由取值非法：" + v.asText();
                }
            }
            if ("entity_type".equals(field) && ("eq".equals(op) || "neq".equals(op))) {
                if (!Set.of("GENERAL", "UNHOOKED", "INST_ENTERPRISE").contains(v.asText())) {
                    return "单位类型取值非法：" + v.asText();
                }
            }
            if ("must_state".equals(op)) {
                return "must_state 已由 declaration_material 的 stated 形态取代，新规则禁止使用";
            }
            if ("declaration_material".equals(field)) {
                String materialReject = materialConditionReject(op, v, c, clauseText);
                if (materialReject != null) return materialReject;
                continue;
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
        if (ruleName != null) {
            String nameReject = nameRuleReject(ruleName, dsl, clauseText);
            if (nameReject != null) return nameReject;
            String groundReject = fieldGroundReject(dsl, clauseText);
            if (groundReject != null) return groundReject;
            String companionReject = companionRuleReject(ruleName, dsl, clauseText);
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
     */
    private String nameRuleReject(String ruleName, JsonNode dsl, String clauseText) {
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
            if (!g.getForbidValues().isEmpty() && g.getField() != null
                    && !scalarValueIn(dsl, g.getField(), g.getForbidValues())) continue;
            if (!g.getArrayContainsValues().isEmpty() && g.getField() != null
                    && !arrayValueContains(dsl, g.getField(), g.getArrayContainsValues().toArray(new String[0]))) continue;
            if (g.getRequireField() != null && hasField(dsl, g.getRequireField())) continue;
            if (!g.getRequireAnyFields().isEmpty() && hasAnyField(dsl, g.getRequireAnyFields())) continue;
            return g.getReason();
        }
        return null;
    }

    /** field 的标量取值是否等于列表中任一值。 */
    private static boolean scalarValueIn(JsonNode dsl, String field, List<String> values) {
        if (dsl == null || !dsl.isArray()) return false;
        for (JsonNode c : dsl) {
            if (!field.equals(c.path("field").asText())) continue;
            JsonNode v = c.path("value");
            if (v.isArray() || v.isContainerNode()) continue;
            for (String value : values) {
                if (value.equals(v.asText())) return true;
            }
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
        }
        return null;
    }

    /**
     * 伴随要求护栏，声明在 semantic-roles.yml 的 dslCompanionRules。
     * 只有当所引条款原文确实声明了这项要求（含接地词）时才拦截，
     * 条款没声明就放行，避免一个政策的判定形状跨政策误杀其它政策的规则。
     */
    private String companionRuleReject(String ruleName, JsonNode dsl, String clauseText) {
        String name = normalizeForMatch(ruleName);
        String ground = normalizeForMatch(clauseText);
        for (DslCompanionRule g : lexiconRegistry.lexicon().getDslCompanionRules()) {
            if (g.getReason() == null || g.getField() == null || g.getGroundPhrases().isEmpty()) continue;
            if (!containsAny(name, g.getNamePhrases().toArray(new String[0]))) continue;
            if (!hasField(dsl, g.getField())) continue;
            if (g.getRequireField() != null && hasField(dsl, g.getRequireField())) continue;
            if (!g.getRequireConditions().isEmpty()
                    && conditionsAllMet(dsl, g.getRequireConditions())) continue;
            if (!conditionsAllMet(dsl, g.getWhenConditions())) continue;
            if (!containsAny(ground, g.getGroundPhrases().toArray(new String[0]))) continue;
            return g.getReason();
        }
        return null;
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

    /** DSL 里是否已包含列表中的所有条件；列表为空视为已满足。 */
    private static boolean conditionsAllMet(JsonNode dsl, List<DslCompanionRule.Condition> conditions) {
        for (DslCompanionRule.Condition c : conditions) {
            if (!hasCondition(dsl, c.getField(), c.getOp(), c.getValue())) return false;
        }
        return true;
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
        if (dsl == null || !dsl.isArray()) return false;
        for (JsonNode c : dsl) {
            if (!field.equals(c.path("field").asText())) continue;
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

    private static boolean isNumericField(String field) {
        return Set.of("lease_term_months", "extension_months", "monthly_rent",
                "appraised_rent", "deposit_amount", "rent_arrears", "lease_area_sqm", "annual_rent",
                "appraised_value", "book_value", "listing_price", "deal_price", "balance_ratio",
                "guarantee_amount", "days_since_assessment", "deal_discount").contains(field);
    }

    /** 保留旧方法供兼容；新拆解按 clause.domain 分组，不再用它做规则场景。 */
    static String scenarioOf(Policy p) {
        Long libraryId = p == null ? null : p.getLibraryId();
        if (libraryId == null) return null;
        return switch (libraryId.intValue()) {
            case 1 -> "asset";
            case 2 -> "guarantee";
            case 3 -> "lease";
            default -> null;
        };
    }

    private void bindReviewScenario(Policy p, List<Rule> drafts) {
        if (drafts.isEmpty()) return;
        Set<String> seen = new HashSet<>();
        for (Rule r : drafts) {
            String scenario = r.getScenario();
            Long setId = r.getSetId();
            if (scenario == null || setId == null) continue;
            String key = scenario + ":" + setId;
            if (!seen.add(key)) continue;
            try {
                List<Long> scenarioIds = jdbc.queryForList(
                        "SELECT id FROM review_scenario WHERE doc_type = ? ORDER BY id LIMIT 1",
                        Long.class, scenario);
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
        s.setGenerationMode("deepseek".equals(mode) ? "llm" : "heuristic");
        s.setPromptVersion("deepseek".equals(mode) ? RULE_PROMPT_VERSION : "heuristic-v1");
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

    private Rule draft(Policy p, Clause c, String code, String name, String severity, List<Map<String, Object>> dsl) {
        Rule r = new Rule();
        r.setCode(code);
        r.setName(name);
        r.setSeverity(severity);
        try {
            r.setDsl(om.writeValueAsString(dsl));
        } catch (Exception e) {
            log.warn("serialize heuristic rule dsl failed policyId={} clauseNo={}", p.getId(), c.getClauseNo(), e);
            r.setDsl("[]");
        }
        r.setClauseRef(c.getClauseNo());
        r.setClauseId(c.getId());
        r.setScenario(scenarioOf(p));
        r.setStatus("draft");
        r.setEnabled(true);
        r.setVersion(1L);
        return r;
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
