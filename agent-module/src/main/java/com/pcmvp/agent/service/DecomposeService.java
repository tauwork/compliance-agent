package com.pcmvp.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.pcmvp.audit.service.HashChainService;
import com.pcmvp.llm.DeepSeekClient;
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
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 政策拆解流水线（M2核心，K1政策拆解五步法落地）：
 *
 *  ① STRUCTURING  全文结构化：按"第X条"正则切分条款（确定性）
 *  ② EXTRACTION   条款要素抽取：条款类型分类（duty/forbid/procedure/authorize）
 *  ③ OBLIGATION   义务清单：义务描述/责任部门/量化阈值/时限
 *  ④ CONTROL_POINT 控制点映射：业务环节（立项/评估/审批/交易）×检查方式（事前/事中/事后）
 *  ⑤ RULE_DRAFT   规则DSL草稿：可量化条款固化为JSON条件数组（status=draft）
 *  ⇒ PENDING_APPROVAL 人工门禁：审批通过→规则批量发布（clause_id回填）、政策置decomposed
 *
 * LLM策略：DeepSeek可用时按提示词抽取（结构化JSON）；不可用时逐级降级为确定性启发式
 * （关键词+正则模板），保证演示链路零外部依赖——判定环节本就不依赖LLM（K2原则）。
 * 每步产出标记 ai/human，人工修正入口见 PUT /api/obligations/{id}。
 */
@Service
public class DecomposeService {

    private static final Logger log = LoggerFactory.getLogger(DecomposeService.class);

    private final PolicyMapper policyMapper;
    private final ClauseMapper clauseMapper;
    private final ObligationMapper obligationMapper;
    private final ControlPointMapper controlPointMapper;
    private final RuleMapper ruleMapper;
    private final RuleService ruleService;
    private final DeepSeekClient llm;
    private final HashChainService chain;
    private final AnchorService anchors;
    private final BlockCodec codec;
    private final PolicyDocService policyDocService;
    private final com.pcmvp.policy.structure.StructureProperties structureProps;
    private final JdbcTemplate jdbc;
    private final ObjectMapper om = new ObjectMapper();

    public DecomposeService(PolicyMapper policyMapper, ClauseMapper clauseMapper,
                            ObligationMapper obligationMapper, ControlPointMapper controlPointMapper,
                            RuleMapper ruleMapper, RuleService ruleService, DeepSeekClient llm, HashChainService chain,
                            AnchorService anchors, BlockCodec codec, PolicyDocService policyDocService,
                            com.pcmvp.policy.structure.StructureProperties structureProps, JdbcTemplate jdbc) {
        this.policyMapper = policyMapper;
        this.clauseMapper = clauseMapper;
        this.obligationMapper = obligationMapper;
        this.controlPointMapper = controlPointMapper;
        this.ruleMapper = ruleMapper;
        this.ruleService = ruleService;
        this.llm = llm;
        this.chain = chain;
        this.anchors = anchors;
        this.codec = codec;
        this.policyDocService = policyDocService;
        this.structureProps = structureProps;
        this.jdbc = jdbc;
    }

    /** 触发拆解：同步执行五步（MVP演示同步即可，量级小） */
    @Transactional
    public Map<String, Object> decompose(Long policyId) {
        long start = System.currentTimeMillis();
        Policy p = policyMapper.selectById(policyId);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "政策不存在");
        if (p.getSourceText() == null || p.getSourceText().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "政策全文为空，无法拆解");
        }
        // 服务端门禁：文件来源的政策必须先确认入库，避免脏 OCR 文本直接进确定性规则
        anchors.requireConfirmed(policyId);
        // 幂等：重复拆解先清旧产物（保留已发布规则）
        clearDecomposeProducts(policyId);

        p.setStatus("decomposing");
        policyMapper.updateById(p);

        // ① 全文结构化（确定性）
        List<Clause> clauses = structuring(p);
        // 0 条不是异常，而是“编号体例未被识别”（纯表格、一、（一）、无条号通知等）。
        // 早退：既避免空集合 IN () 触发 SQL 语法错误，也给调用方一个可读结果。
        if (clauses.isEmpty()) {
            p.setStatus("draft"); // 没切出条款，不能标记为已拆解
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
        // ②+③+④ 要素抽取/义务/控制点（LLM优先，降级启发式）
        String mode = "deepseek";
        boolean llmOk = false;
        if (llm.isConfigured()) {
            try {
                llmDecompose(p, clauses);
                llmOk = true;
            } catch (Exception e) {
                llmOk = false; // 结构化输出解析失败等 → 降级
                log.warn("llm decompose failed policyId={} fallback=heuristic", policyId, e);
            }
        }
        if (!llmOk) {
            mode = "demo-fallback";
            heuristicDecompose(clauses);
        }
        // ⑤ 规则草稿（同模式）
        List<Rule> drafts = mode.equals("deepseek")
                ? ruleDraftsFromLlm(p, clauses)
                : ruleDraftsHeuristic(p, clauses);
        for (Rule r : drafts) {
            ruleService.place(r);
            ruleMapper.insert(r);
        }
        bindReviewScenario(p, drafts);

        p.setStatus("decomposed"); // 五级产物齐备，进入待审批（门禁在规则维度）
        policyMapper.updateById(p);

        chain.append("POLICY-" + policyId, "POLICY_DECOMPOSE", "decompose", String.valueOf(policyId),
                Map.of("clauses", clauses.size(), "ruleDrafts", drafts.size(), "mode", mode));

        long obligationCount = obligationMapper.selectCount(new LambdaQueryWrapper<Obligation>()
                .in(Obligation::getClauseId, clauses.stream().map(Clause::getId).toList()));
        log.info("policy decompose completed policyId={} mode={} clauses={} obligations={} ruleDrafts={} cost={}ms",
                policyId, mode, clauses.size(), obligationCount, drafts.size(), System.currentTimeMillis() - start);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policyId", policyId);
        out.put("mode", mode);
        out.put("clauses", clauses.size());
        out.put("obligations", obligationCount);
        out.put("ruleDrafts", drafts.size());
        out.put("message", "拆解完成，规则草稿待人工门禁审批后发布");
        return out;
    }

    /** 人工门禁审批：approved=true → 全部草稿发布（clause_id回填）；false → 草稿驳回 */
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

    /**
     * 全文结构化：v2 结构层已生成 clause 时直接读库，不再二次切分；
     * 没有 clause 时先 rebuild 一次（v2 会生成 clause），仍没有才回退旧正则，保证未回填的旧政策仍可拆解。
     */
    List<Clause> structuring(Policy p) {
        List<Clause> active = activeClauses(p.getId());
        if (!active.isEmpty()) {
            return active;
        }
        // 只有 v2 打开时才尝试结构层重建；关闭时重建是 delete-all 旧逻辑，不应在拆解里顺手改分片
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
        // 空条款只用于人工补录，不进 LLM；否则 prompt 里会出现“第X条”但没有任何内容
        return clauseMapper.selectList(new LambdaQueryWrapper<Clause>()
                        .eq(Clause::getPolicyId, policyId)
                        .eq(Clause::getStatus, "active")
                        .orderByAsc(Clause::getId))
                .stream()
                .filter(c -> c.getContent() != null && !c.getContent().isBlank())
                .toList();
    }

    /** 旧切分器：只在结构层没有产出 clause 时兜底使用。 */
    @Deprecated
    private List<Clause> legacyStructuring(Policy p) {
        String source = p.getSourceText();
        String[] parts = CLAUSE_P.split(source);
        Matcher m = CLAUSE_P.matcher(source);
        List<String> nos = new ArrayList<>();
        while (m.find()) nos.add(m.group(1));

        // 先组装、再定位、最后入库：定位要按条款顺序一次扫完，避免每次重读块索引
        List<Clause> pending = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        // parts[0]=前言；nos[i]对应parts[i+1]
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

    /**
     * 只清本政策的拆解产物，不删 clause（clause 是引用真相，重建时只标 obsolete）。
     * <p>原实现 {@code controlPointMapper.delete(null)} 会在重拆一个政策时清空全库控制点。
     */
    private void clearDecomposeProducts(Long policyId) {
        // 幂等：先删本政策上一轮未发布规则（draft/trial/rejected），避免 uk_rule_code 冲突；
        // 已发布规则保留，新草稿编号从已有最大序号之后继续。
        ruleMapper.delete(new LambdaQueryWrapper<Rule>()
                .likeRight(Rule::getCode, "D-" + policyId + "-")
                .and(w -> w.ne(Rule::getStatus, "published").or().isNull(Rule::getStatus)));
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

    // ---------------- ②③④ LLM路径 ----------------

    private void llmDecompose(Policy p, List<Clause> clauses) {
        StringBuilder sb = new StringBuilder();
        sb.append("以下是《").append(p.getTitle()).append("》的条款列表，请逐条抽取义务并输出JSON数组，每项格式：\n");
        sb.append("{\"clauseNo\":\"第X条\",\"type\":\"duty|forbid|procedure|authorize\",\"obligation\":\"义务描述\",\"dept\":\"责任部门\",\"threshold\":\"量化阈值（无则空）\",\"deadline\":\"时限（无则空）\",\"bizStage\":\"立项|评估|审批|交易|签约\",\"checkMode\":\"事前|事中|事后\"}\n");
        sb.append("只输出JSON数组，不要其他文字。条款列表：\n");
        for (Clause c : clauses) {
            sb.append(c.getClauseNo()).append("：").append(c.getContent()).append("\n");
        }
        String resp = llm.chat("decompose",
                "你是国资监管政策拆解专家，输出严格的JSON，不要markdown代码块。", sb.toString());
        if (resp.startsWith("[LLM_UNAVAILABLE]")) throw new IllegalStateException("llm unavailable");
        JsonNode arr = parseJsonArray(resp);
        if (arr == null) throw new IllegalStateException("llm output not json");
        Map<String, Integer> seen = new java.util.HashMap<>();
        for (JsonNode n : arr) {
            Clause c = findByNo(clauses, n.path("clauseNo").asText(), seen);
            if (c == null) continue;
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
            cp.setCheckMode("成交价".equals("") || c.getContent().contains("成交") ? "事后" : "事前");
            cp.setBindFields("");
            controlPointMapper.insert(cp);
        }
    }

    private String extract(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? m.group(1) : "";
    }

    // ---------------- ⑤ 规则草稿 ----------------

    private List<Rule> ruleDraftsFromLlm(Policy p, List<Clause> clauses) {
        List<Rule> out = new ArrayList<>();
        String scenario = scenarioOf(p);
        StringBuilder sb = new StringBuilder();
        sb.append("以下是条款列表。请仅对可量化判定的条款生成规则DSL草稿，输出JSON数组，每项：\n");
        sb.append("{\"clauseNo\":\"第X条\",\"name\":\"规则名\",\"severity\":\"红|黄|蓝\",\"dsl\":[{\"field\":\"字段名\",\"op\":\"eq|neq|gt|gte|lt|lte|in|lt_field\",\"value\":值}]}\n");
        sb.append("字段与取值域（value必须严格取下列枚举值，禁止自造取值）：\n");
        appendFieldGuide(sb, scenario);
        sb.append("【关键】规则DSL描述的是「违规命中条件」——规则命中即预警。\n");
        sb.append("注意：合规情形绝不能作为命中条件。只输出JSON数组。\n条款：\n");
        for (Clause c : clauses) sb.append(c.getClauseNo()).append("：").append(c.getContent()).append("\n");
        String resp = llm.chat("decompose", "你是规则引擎专家，输出严格JSON数组，不要markdown。", sb.toString());
        if (resp.startsWith("[LLM_UNAVAILABLE]")) return ruleDraftsHeuristic(p, clauses);
        JsonNode arr = parseJsonArray(resp);
        if (arr == null) return ruleDraftsHeuristic(p, clauses);
        int i = nextRuleIndex(p.getId());
        Map<String, Integer> seen = new java.util.HashMap<>();
        for (JsonNode n : arr) {
            Clause c = findByNo(clauses, n.path("clauseNo").asText(), seen);
            if (c == null) {
                // 规则必须能回指条款；LLM 编造或编号写法不一致的草稿不入库
                log.warn("llm rule clauseNo not matched, skip policyId={} clauseNo={}",
                        p.getId(), n.path("clauseNo").asText());
                continue;
            }
            if (!validateDsl(n.path("dsl"), scenario)) {
                continue; // 值域校验不过（LLM幻觉取值）→ 丢弃该草稿
            }
            Rule r = new Rule();
            r.setCode("D-" + p.getId() + "-" + (i++));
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
            r.setScenario(scenario);
            r.setStatus("draft");
            r.setEnabled(true);
            r.setVersion(1L);
            out.add(r);
        }
        return out;
    }

    /** 规则生成提示词按场景切换字段表：租赁用租期/租金/押金/欠租，担保用余额/担保额等。 */
    private void appendFieldGuide(StringBuilder sb, String scenario) {
        if ("lease".equals(scenario)) {
            sb.append("- lease_term_months：数值，租赁期限（月）。5 年填 60，10 年填 120\n");
            sb.append("- monthly_rent：数值，月租金（元）\n");
            sb.append("- market_rent_ref：数值，市场参考租金（元/月）\n");
            sb.append("- deposit_amount：数值，押金/履约保证金（元）\n");
            sb.append("- rent_arrears：数值，拖欠租金金额（元）\n");
            sb.append("- is_renewal：布尔，本次是否续租/续签\n");
            sb.append("- resolution_no：字符串，审批/备案/决议文号，空串表示缺失\n");
            sb.append("lt_field的value为另一字段名。示例：\n");
            sb.append("条款「租赁期限一般不得超过 5 年」的违规情形是超过 60 个月：\n");
            sb.append("{\"clauseNo\":\"第二十六条\",\"name\":\"租赁期限超五年未经批准\",\"severity\":\"黄\",\"dsl\":[{\"field\":\"lease_term_months\",\"op\":\"gt\",\"value\":60}]}\n");
            sb.append("条款「非公开招租租金不得低于市场参考租金」的违规情形是月租金低于市场参考：\n");
            sb.append("{\"clauseNo\":\"第十二条\",\"name\":\"租金低于市场参考价\",\"severity\":\"黄\",\"dsl\":[{\"field\":\"monthly_rent\",\"op\":\"lt_field\",\"value\":\"market_rent_ref\"}]}\n");
            sb.append("条款「拖欠租金超过押金金额」的违规情形是押金小于欠租：\n");
            sb.append("{\"clauseNo\":\"第二十九条\",\"name\":\"拖欠租金超过押金\",\"severity\":\"黄\",\"dsl\":[{\"field\":\"deposit_amount\",\"op\":\"lt_field\",\"value\":\"rent_arrears\"}]}\n");
            sb.append("条款「未经审批或备案擅自对外出租」的违规情形是审批文号缺失：\n");
            sb.append("{\"clauseNo\":\"第八条\",\"name\":\"未经审批或备案擅自出租\",\"severity\":\"红\",\"dsl\":[{\"field\":\"resolution_no\",\"op\":\"eq\",\"value\":\"\"}]}\n");
            sb.append("\n");
            return;
        }
        if ("guarantee".equals(scenario)) {
            sb.append("- balance_ratio：数值，担保余额占净资产比例（如 0.5）\n");
            sb.append("- guarantee_amount：数值，担保金额（万元）\n");
            sb.append("- guaranteeee_rating：字符串，被担保方评级\n");
            sb.append("- counter_guarantee：布尔，是否落实反担保\n");
            sb.append("- is_holding_sub：布尔，是否控股子企业\n");
            sb.append("- resolution_no：字符串，决议文号，空串表示缺失\n");
            sb.append("- exemption：布尔\n");
            sb.append("lt_field的value为另一字段名。\n\n");
            return;
        }
        sb.append("- disposal_mode：字符串枚举，只能取「进场挂牌转让」或「非公开协议转让」\n");
        sb.append("- exemption：布尔\n");
        sb.append("- book_value/appraised_value/listing_price/deal_price：数值（万元）\n");
        sb.append("- resolution_no：字符串，空串表示缺失\n");
        sb.append("- days_since_assessment：数值（天数）\n");
        sb.append("- deal_discount：数值（成交价/挂牌价比值，如0.9）\n");
        sb.append("lt_field的value为另一字段名。\n\n");
        sb.append("示例：\n");
        sb.append("条款「账面价值达到80万元的应当进场交易」的违规情形是非公开协议转让且无豁免且金额达标，故：\n");
        sb.append("{\"clauseNo\":\"第一条\",\"name\":\"应进场未进场\",\"severity\":\"红\",\"dsl\":[{\"field\":\"disposal_mode\",\"op\":\"eq\",\"value\":\"非公开协议转让\"},{\"field\":\"exemption\",\"op\":\"eq\",\"value\":false},{\"field\":\"book_value\",\"op\":\"gte\",\"value\":80}]}\n");
        sb.append("条款「评估结果有效期1年」的违规情形是超期，故：\n");
        sb.append("{\"clauseNo\":\"第二条\",\"name\":\"评估报告超有效期\",\"severity\":\"红\",\"dsl\":[{\"field\":\"days_since_assessment\",\"op\":\"gt\",\"value\":365}]}\n");
        sb.append("条款「应当形成书面决议」的违规情形是决议编号缺失，故：\n");
        sb.append("{\"clauseNo\":\"第三条\",\"name\":\"决策程序要件缺失\",\"severity\":\"黄\",\"dsl\":[{\"field\":\"resolution_no\",\"op\":\"eq\",\"value\":\"\"}]}\n\n");
    }

    /** 确定性降级：关键词模板生成规则草稿（演示政策全部覆盖） */
    List<Rule> ruleDraftsHeuristic(Policy p, List<Clause> clauses) {
        if ("lease".equals(scenarioOf(p))) {
            return leaseRuleDraftsHeuristic(p, clauses);
        }
        if ("guarantee".equals(scenarioOf(p))) {
            return guaranteeRuleDraftsHeuristic(p, clauses);
        }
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

    /** 租赁场景的确定性规则草稿：租期、租金、押金、欠租、审批文号。 */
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

    /** 担保场景的确定性规则草稿：反担保、决议、担保余额占净资产比例。 */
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

    /**
     * LLM规则草稿确定性校验（防幻觉兜底）：
     * 字段必须在值域表内；disposal_mode的eq/neq取值必须在枚举内；
     * lt_field的value必须是合法字段名。校验不过的草稿不入库。
     */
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
        // 未归集：不预设业务字段，放行全部已知字段，等人工归集后再收紧
        return ALL_FIELDS;
    }

    /** 向后兼容：默认按资产处置字段校验。 */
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

    /**
     * 政策所属知识库 → 审核场景 / 规则集场景。
     * <p>库 1/2/3 分别对应 asset/guarantee/lease；库 4（未归类）返回 null，
     * 由 {@link RuleService#place(Rule)} 自动落到「未归集」规则集。
     */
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

    /**
     * 把本轮规则所属规则集挂到同场景的审核场景。
     * <p>审核场景与规则集通过 review_scenario_rule_set 关联；V30 迁移已按 scenario 预置，
     * 这里再幂等补一次，兼容历史库或运营手工删掉关联的情况。
     */
    private void bindReviewScenario(Policy p, List<Rule> drafts) {
        String scenario = scenarioOf(p);
        if (scenario == null || drafts.isEmpty()) return;
        Long setId = drafts.get(0).getSetId();
        if (setId == null) return;
        try {
            List<Long> scenarioIds = jdbc.queryForList(
                    "SELECT id FROM review_scenario WHERE doc_type = ? ORDER BY id LIMIT 1",
                    Long.class, scenario);
            if (scenarioIds.isEmpty()) return;
            jdbc.update("INSERT INTO review_scenario_rule_set (scenario_id, set_id) VALUES (?, ?) "
                            + "ON CONFLICT (scenario_id, set_id) DO NOTHING",
                    scenarioIds.get(0), setId);
        } catch (DataAccessException e) {
            log.warn("bind review scenario skipped policyId={} scenario={} setId={} reason={}",
                    p.getId(), scenario, setId, e.getMessage());
        }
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

    /** 本政策已有规则的最大序号 + 1，避免与保留下来的已发布规则撞 uk_rule_code。 */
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
                // 手工编码不符合 D-<policyId>-<n> 时跳过
            }
        }
        return max + 1;
    }

    private Clause findByNo(List<Clause> clauses, String no) {
        return findByNo(clauses, no, null);
    }

    /**
     * 重复条号（同一政策两条“第五条”）按出现顺序匹配：第一次取第 1 条，第二次取第 2 条。
     * <p>不按 clause_no 建唯一索引，是因为历史数据与附件条款都可能重复；这里只保证 LLM 回填尽量不串条。
     */
    private Clause findByNo(List<Clause> clauses, String no, Map<String, Integer> seen) {
        List<Clause> matches = clauses.stream()
                .filter(c -> no != null && no.equals(c.getClauseNo()))
                .toList();
        if (matches.isEmpty()) {
            return null;
        }
        if (matches.size() > 1) {
            log.warn("duplicate clauseNo in policy, match by occurrence clauseNo={} count={}", no, matches.size());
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
}
