package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.service.HashChainService;
import com.pcmvp.llm.DeepSeekClient;
import com.pcmvp.policy.classify.PolicyScenarioDetector;
import com.pcmvp.policy.domain.Clause;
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
import com.pcmvp.policy.service.PolicyDocService;
import com.pcmvp.policy.structure.StructureProperties;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleSource;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleSourceMapper;
import com.pcmvp.rule.service.RuleService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final String RULE_PROMPT_VERSION = "rule-v2";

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
    private final StructureProperties structureProps;
    private final JdbcTemplate jdbc;
    private final PolicyScenarioDetector scenarioDetector;
    private final ObjectMapper om = new ObjectMapper();

    public DecomposeService(PolicyMapper policyMapper, ClauseMapper clauseMapper,
                            ObligationMapper obligationMapper, ControlPointMapper controlPointMapper,
                            RuleMapper ruleMapper, RuleSourceMapper ruleSourceMapper, RuleService ruleService,
                            DeepSeekClient llm, HashChainService chain, AnchorService anchors, BlockCodec codec,
                            PolicyDocService policyDocService, StructureProperties structureProps,
                            JdbcTemplate jdbc, PolicyScenarioDetector scenarioDetector) {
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
        this.structureProps = structureProps;
        this.jdbc = jdbc;
        this.scenarioDetector = scenarioDetector;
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

        // ⑤ 规则草稿：按 clause.domain 分组
        List<Rule> drafts;
        if (mode.equals("deepseek")) {
            try {
                drafts = ruleDraftsFromLlm(p, clauses, domains);
            } catch (Exception e) {
                log.warn("llm rule draft failed policyId={} fallback=heuristic", policyId, e);
                drafts = ruleDraftsHeuristic(p, clauses, domains);
            }
        } else {
            drafts = ruleDraftsHeuristic(p, clauses, domains);
        }
        List<Rule> stored = new ArrayList<>();
        for (Rule r : drafts) {
            String domain = r.getClauseId() == null ? null : domains.get(r.getClauseId());
            if (domain == null || PolicyScenarioDetector.GENERAL.equals(domain)) {
                continue;
            }
            r.setScenario(domain);
            ruleService.place(r);
            ruleMapper.insert(r);
            recordRuleSource(p, r, domain, mode);
            stored.add(r);
        }
        bindReviewScenario(p, stored);

        p.setClassification(detection.policyType());
        long obligationCount = obligationMapper.selectCount(new LambdaQueryWrapper<Obligation>()
                .in(Obligation::getClauseId, clauses.stream().map(Clause::getId).toList()));
        boolean noObligation = obligationCount == 0;
        p.setStatus(noObligation ? "draft" : "decomposed");
        policyMapper.updateById(p);

        chain.append("POLICY-" + policyId, "POLICY_DECOMPOSE", "decompose", String.valueOf(policyId),
                Map.of("clauses", clauses.size(), "ruleDrafts", stored.size(), "mode", mode,
                        "classification", detection.policyType()));

        log.info("policy decompose completed policyId={} mode={} classification={} clauses={} "
                        + "obligations={} ruleDrafts={} domains={} cost={}ms",
                policyId, mode, detection.policyType(), clauses.size(), obligationCount, stored.size(),
                detection.domainStats(), System.currentTimeMillis() - start);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policyId", policyId);
        out.put("mode", mode);
        out.put("classification", detection.policyType());
        out.put("domains", detection.domainStats());
        out.put("clauses", clauses.size());
        out.put("obligations", obligationCount);
        out.put("ruleDrafts", stored.size());
        out.put("message", noObligation
                ? "拆解完成，但未生成任何义务。可能原因：条款引用未匹配、业务场景不匹配或内容无可抽取要素。"
                : "拆解完成，规则草稿按业务域归入对应规则集，待人工门禁审批后发布");
        return out;
    }

    @Transactional
    public Map<String, Object> approve(Long policyId, boolean approved, String comment) {
        Policy p = policyMapper.selectById(policyId);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        List<Rule> drafts = ruleMapper.selectList(new LambdaQueryWrapper<Rule>()
                .eq(Rule::getStatus, "draft").like(Rule::getCode, "D-" + policyId + "-"));
        int published = 0;
        for (Rule r : drafts) {
            r.setStatus(approved ? "published" : "rejected");
            r.touch();
            ruleMapper.updateById(r);
            if (approved) published++;
        }
        chain.append("POLICY-" + policyId, "POLICY_DECOMPOSE", approved ? "approve" : "reject",
                String.valueOf(policyId), Map.of("rules", drafts.size(), "comment", comment == null ? "" : comment));
        log.info("policy decompose gate policyId={} approved={} rulesHandled={} published={}",
                policyId, approved, drafts.size(), published);
        return Map.of("policyId", policyId, "approved", approved, "rulesHandled", drafts.size(), "published", published);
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

    private void llmDecompose(Policy p, List<Clause> clauses) {
        List<ClauseRef> refs = clauseRefs(clauses);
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
            if (!n.path("type").asText("").isBlank()) {
                c.setClauseType(n.path("type").asText());
                clauseMapper.updateById(c);
            }
            Obligation o = new Obligation();
            o.setClauseId(c.getId());
            o.setDescription(n.path("obligation").asText(c.getContent()));
            o.setDept(n.path("dept").asText("资产管理部"));
            o.setThreshold(n.path("threshold").asText(""));
            o.setDeadline(n.path("deadline").asText(""));
            o.setRevisedBy("ai");
            obligationMapper.insert(o);
            ControlPoint cp = new ControlPoint();
            cp.setObligationId(o.getId());
            cp.setBizStage(n.path("bizStage").asText("交易"));
            cp.setCheckMode(n.path("checkMode").asText("事前"));
            cp.setBindFields("");
            controlPointMapper.insert(cp);
        }
        if (skipped > 0) {
            log.warn("llm obligation items skipped policyId={} skipped={} total={}",
                    p.getId(), skipped, arr.size());
        }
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

    private List<Rule> ruleDraftsFromLlm(Policy p, List<Clause> clauses, Map<Long, String> domains) {
        Map<String, List<Clause>> groups = groupByDomain(clauses, domains);
        if (groups.isEmpty()) return List.of();
        List<Rule> out = new ArrayList<>();
        int index = nextRuleIndex(p.getId());
        for (Map.Entry<String, List<Clause>> entry : groups.entrySet()) {
            String domain = entry.getKey();
            List<Clause> group = entry.getValue();
            List<ClauseRef> refs = clauseRefs(group);
            StringBuilder sb = new StringBuilder();
            sb.append("以下是业务域为 ").append(domain).append(" 的条款列表。\n");
            sb.append("请仅对可量化判定的条款生成规则 DSL 草稿，输出 JSON 数组，每项：\n");
            sb.append("{\"clauseRef\":\"C1\",\"name\":\"规则名\",\"severity\":\"红|黄|蓝\",");
            sb.append("\"evidenceQuote\":\"原文依据片段\",");
            sb.append("\"dsl\":[{\"field\":\"字段名\",\"op\":\"eq|neq|gt|gte|lt|lte|in|lt_field\",\"value\":值}]}\n");
            sb.append("字段与取值域（value 必须严格取下列枚举值，禁止自造取值）：\n");
            appendFieldGuide(sb, domain);
            sb.append("【关键】规则 DSL 描述的是「违规命中条件」——规则命中即预警。\n");
            sb.append("合规情形绝不能作为命中条件。必须原样返回输入中的 clauseRef。只输出 JSON 数组。\n条款：\n");
            for (ClauseRef ref : refs) {
                Clause c = ref.clause();
                sb.append('[').append(ref.ref()).append("] ").append(c.getClauseNo());
                if (c.getTitle() != null && !c.getTitle().isBlank()) {
                    sb.append("（").append(c.getTitle()).append("）");
                }
                sb.append("\n").append(c.getContent()).append("\n");
            }
            String resp = llm.chat("decompose",
                    "你是规则引擎专家，输出严格 JSON 数组，不要 markdown。", sb.toString());
            if (resp == null || resp.startsWith("[LLM_UNAVAILABLE]")) {
                log.warn("llm rule draft unavailable policyId={} domain={} fallback=heuristic",
                        p.getId(), domain);
                return ruleDraftsHeuristic(p, clauses, domains);
            }
            JsonNode arr = parseJsonArray(resp);
            if (arr == null) {
                log.warn("llm rule draft json failed policyId={} domain={}", p.getId(), domain);
                continue;
            }
            Map<String, Integer> seenRef = new LinkedHashMap<>();
            Map<String, Integer> seenNo = new LinkedHashMap<>();
            Map<String, Integer> seenTitle = new LinkedHashMap<>();
            for (JsonNode n : arr) {
                Clause c = resolveClause(refs, n, seenRef, seenNo, seenTitle);
                if (c == null) {
                    log.warn("llm rule clause ref not matched policyId={} domain={} clauseRef={} clauseNo={} title={}",
                            p.getId(), domain, n.path("clauseRef").asText(""),
                            n.path("clauseNo").asText(""), n.path("title").asText(""));
                    continue;
                }
                if (!validateDsl(n.path("dsl"), domain)) {
                    log.warn("llm rule dsl rejected policyId={} domain={} clauseRef={}",
                            p.getId(), domain, n.path("clauseRef").asText(""));
                    continue;
                }
                Rule r = new Rule();
                r.setCode("D-" + p.getId() + "-" + (index++));
                r.setName(n.path("name").asText("规则草稿"));
                r.setSeverity(n.path("severity").asText("黄"));
                try {
                    r.setDsl(om.writeValueAsString(n.path("dsl")));
                } catch (Exception e) {
                    log.warn("serialize llm rule dsl failed policyId={} clauseNo={}", p.getId(),
                            c.getClauseNo(), e);
                    continue;
                }
                r.setClauseRef(c.getClauseNo());
                r.setClauseId(c.getId());
                r.setScenario(domain);
                r.setStatus("draft");
                r.setEnabled(true);
                r.setVersion(1L);
                out.add(r);
            }
        }
        return out;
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
        if ("lease".equals(scenario)) {
            sb.append("- lease_term_months：数值，租赁期限（月）。5 年填 60，10 年填 120\n");
            sb.append("- monthly_rent：数值，月租金（元）\n");
            sb.append("- market_rent_ref：数值，市场参考租金（元/月）\n");
            sb.append("- deposit_amount：数值，押金/履约保证金（元）\n");
            sb.append("- rent_arrears：数值，拖欠租金金额（元）\n");
            sb.append("- is_renewal：布尔，本次是否续租/续签\n");
            sb.append("- resolution_no：字符串，审批/备案/决议文号，空串表示缺失\n");
            sb.append("示例：{\"clauseRef\":\"C1\",\"name\":\"租赁期限超十年\",\"severity\":\"黄\",");
            sb.append("\"evidenceQuote\":\"租赁期限一般不超过十年\",");
            sb.append("\"dsl\":[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":120}]}\n\n");
            return;
        }
        if ("guarantee".equals(scenario)) {
            sb.append("- balance_ratio：数值，担保余额占净资产比例（如 0.5）\n");
            sb.append("- guarantee_amount：数值，担保金额（万元）\n");
            sb.append("- guaranteeee_rating：字符串，被担保方评级\n");
            sb.append("- counter_guarantee：布尔，是否落实反担保\n");
            sb.append("- is_holding_sub：布尔，是否控股子企业\n");
            sb.append("- resolution_no：字符串，决议文号，空串表示缺失\n");
            sb.append("- exemption：布尔\n\n");
            return;
        }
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
                r = draft(p, c, code, "租金低于市场参考价", "黄",
                        List.of(Map.of("field", "monthly_rent", "op", "lt_field", "value", "market_rent_ref")));
            } else if ((s.contains("未经") && (s.contains("审批") || s.contains("备案")))
                    && (s.contains("出租") || s.contains("对外出租"))) {
                r = draft(p, c, code, "未经审批或备案擅自出租", "红",
                        List.of(Map.of("field", "resolution_no", "op", "eq", "value", "")));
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
            "disposal_mode", "exemption", "book_value", "appraised_value", "listing_price",
            "deal_price", "resolution_no", "days_since_assessment", "deal_discount");
    private static final Set<String> GUARANTEE_FIELDS = Set.of(
            "balance_ratio", "guarantee_amount", "guaranteeee_rating", "counter_guarantee",
            "is_holding_sub", "resolution_no", "exemption");
    private static final Set<String> LEASE_FIELDS = Set.of(
            "lease_term_months", "monthly_rent", "market_rent_ref", "deposit_amount",
            "rent_arrears", "is_renewal", "resolution_no", "exemption");
    private static final Set<String> ALL_FIELDS = allFields();
    private static final Set<String> DISPOSAL_MODES = Set.of("进场挂牌转让", "非公开协议转让");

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
        if (dsl == null || !dsl.isArray() || dsl.isEmpty()) return false;
        Set<String> fields = fieldsFor(scenario);
        for (JsonNode c : dsl) {
            String field = c.path("field").asText();
            String op = c.path("op").asText();
            JsonNode v = c.path("value");
            if (!fields.contains(field)) return false;
            if ("lt_field".equals(op)) {
                if (!fields.contains(v.asText())) return false;
                continue;
            }
            if ("in".equals(op)) {
                if (!v.isArray()) return false;
                continue;
            }
            if ("disposal_mode".equals(field) && ("eq".equals(op) || "neq".equals(op))) {
                if (!DISPOSAL_MODES.contains(v.asText())) return false;
            }
            if (v.isNull() || v.isMissingNode()) return false;
        }
        return true;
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

    private void recordRuleSource(Policy p, Rule r, String domain, String mode) {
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

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
