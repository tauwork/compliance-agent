package com.pcmvp.audit.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pcmvp.audit.domain.PrecheckOpinion;
import com.pcmvp.audit.domain.RiskEvent;
import com.pcmvp.audit.mapper.PrecheckOpinionMapper;
import com.pcmvp.audit.mapper.RiskEventMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleVersion;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.mapper.RuleVersionMapper;
import com.pcmvp.rule.model.RuleHit;
import com.pcmvp.rule.service.RuleVersionSelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 预审共享内核（三场景复用）：意见单构建落库、带病提交风险事件生成（幂等）、哈希链留痕。
 */
@Service
public class PrecheckSupport {

    private static final Logger log = LoggerFactory.getLogger(PrecheckSupport.class);

    /** 各场景规则的处置建议（演示口径，条款级映射） */
    static final Map<String, String> ADVICE = Map.ofEntries(
            Map.entry("R1", "建议撤回本次申报，转入进场挂牌转让流程；或补充豁免情形证明材料并履行批准程序。"),
            Map.entry("R2", "评估结果已超1年有效期，建议委托重新评估后再行申报。"),
            Map.entry("R3", "首次挂牌价不得低于经核准或备案的评估结果，建议挂牌价不低于评估值。"),
            Map.entry("R4", "请补齐党委会/董事会决议编号及决策文件后再提交。"),
            Map.entry("R5", "成交价显著低于挂牌价，建议重新决策并书面说明理由。"),
            Map.entry("G1", "担保余额已超净资产50%红线，建议压降存量担保或暂缓新增对外担保。"),
            Map.entry("G2", "被担保方资质不符合要求，建议终止本次担保或待其评级提升、落实足额反担保后再议。"),
            Map.entry("G3", "请补齐党委会/董事会决议编号及决策文件后再提交。"),
            Map.entry("G4", "非控股子企业担保须落实足额反担保措施，建议补充反担保协议后再提交。"),
            Map.entry("L1", "非公开招租仅限《政府物业出租管理办法》第十二条法定情形，请补充理由与证明材料，或转入公开招租流程。"),
            Map.entry("L2", "单次租期超过5年上限，建议调整为不超过60个月，或重新评估后按规定报批。"),
            Map.entry("L3", "租赁价格低于评估价，建议以财政部门备案的评估结果为基础重新确定。"),
            Map.entry("L4", "到期续签应重新履行评估、竞价与决策程序，不得直接续签，请退回走全流程。"));

    private final PrecheckOpinionMapper opinionMapper;
    private final RiskEventMapper riskMapper;
    private final RuleMapper ruleMapper;
    private final RuleVersionMapper versionMapper;
    private final HashChainService chain;
    private final ObjectMapper om = new ObjectMapper();

    public PrecheckSupport(PrecheckOpinionMapper opinionMapper, RiskEventMapper riskMapper,
                           RuleMapper ruleMapper, RuleVersionMapper versionMapper, HashChainService chain) {
        this.opinionMapper = opinionMapper;
        this.riskMapper = riskMapper;
        this.ruleMapper = ruleMapper;
        this.versionMapper = versionMapper;
        this.chain = chain;
    }

    /** 生成并落库预审意见单。scenario 与 declarationId 一起构成意见单归属；租赁场景写入条线快照。 */
    @Transactional
    public PrecheckOpinion buildOpinion(Long declarationId, String scenario,
                                        com.pcmvp.audit.review.AuditVerdict verdict, String leaseSegment) {
        PrecheckOpinion op = new PrecheckOpinion();
        op.setDeclarationId(declarationId);
        op.setScenario(scenario);
        op.setLeaseSegment(leaseSegment);
        op.setResult(verdict.result());
        op.setHits(verdict.hitsJson());
        op.setFactSnapshot(verdict.factSnapshot());
        String versionIds = versionIdsFor(verdict.hits());
        op.setRuleVersionIds(versionIds);
        op.setRuleSetVersion(versionIds == null || versionIds.isBlank() ? "rule-dsl-fallback" : "rule_version");
        if (verdict.policyIds() != null && !verdict.policyIds().isEmpty()) {
            op.setPolicyIds(verdict.policyIds().stream().map(String::valueOf).collect(Collectors.joining(",")));
        }
        op.setCreatedAt(LocalDateTime.now());
        opinionMapper.insert(op);
        return op;
    }

    private String versionIdsFor(List<RuleHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return null;
        }
        try {
            List<String> codes = hits.stream().map(RuleHit::getCode).filter(Objects::nonNull).distinct().toList();
            if (codes.isEmpty()) {
                return null;
            }
            List<Rule> rules = ruleMapper.selectList(new LambdaQueryWrapper<Rule>().in(Rule::getCode, codes));
            List<Long> ruleIds = rules.stream().map(Rule::getId).filter(Objects::nonNull).toList();
            if (ruleIds.isEmpty()) {
                return null;
            }
            LocalDateTime now = LocalDateTime.now();
            List<RuleVersion> versions = versionMapper.selectList(new LambdaQueryWrapper<RuleVersion>()
                    .in(RuleVersion::getRuleId, ruleIds));
            Map<Long, List<RuleVersion>> byRule = versions.stream()
                    .collect(Collectors.groupingBy(RuleVersion::getRuleId));
            List<String> ids = new java.util.ArrayList<>();
            for (Rule rule : rules) {
                List<RuleVersion> rows = byRule.getOrDefault(rule.getId(), List.of());
                String dsl = RuleVersionSelector.effectiveDsl(rule.getDsl(), rows, now);
                rows.stream()
                        .filter(version -> "active".equalsIgnoreCase(version.getStatus()))
                        .filter(version -> dsl != null && dsl.equals(version.getDsl()) && version.getId() != null)
                        .max(java.util.Comparator.comparingInt(version ->
                                version.getVersionNo() == null ? 0 : version.getVersionNo()))
                        .ifPresent(version -> ids.add(String.valueOf(version.getId())));
            }
            return ids.isEmpty() ? null : String.join(",", ids);
        } catch (Exception e) {
            log.warn("rule version snapshot skipped", e);
            return null;
        }
    }

    /** 带病提交→风险事件（幂等）+哈希链留痕。返回本次新写入的条数。租赁场景写入条线，非租赁传 null。 */
    @Transactional
    public int createRiskEvents(String eventRef, String summary, Map<String, Object> fact,
                                java.util.List<RuleHit> hits, String leaseSegment) {
        int created = 0;
        for (RuleHit h : hits) {
            RiskEvent e = new RiskEvent();
            e.setEventRef(eventRef);
            e.setRuleCode(h.getCode());
            e.setRuleName(h.getName());
            e.setSeverity(h.getSeverity());
            e.setLeaseSegment(leaseSegment);
            e.setSummary(summary + "：" + h.getName());
            try {
                e.setDetail(om.writeValueAsString(fact));
            } catch (Exception ex) {
                log.warn("serialize risk detail failed eventRef={} rule={}", eventRef, h.getCode(), ex);
                e.setDetail("{}");
            }
            e.setStatus("new");
            e.setCreatedAt(LocalDateTime.now());
            Long exists = riskMapper.selectCount(new LambdaQueryWrapper<RiskEvent>()
                    .eq(RiskEvent::getEventRef, eventRef)
                    .eq(RiskEvent::getRuleCode, h.getCode()));
            if (exists == 0) {
                riskMapper.insert(e);
                created++;
                chain.append(eventRef, "RISK_EVENT", "create",
                        e.getId() == null ? eventRef : String.valueOf(e.getId()),
                        Map.of("rule", h.getCode(), "severity", h.getSeverity()));
            }
        }
        if (created > 0) {
            log.info("risk events created eventRef={} created={}", eventRef, created);
        }
        return created;
    }

    /** 命中明细 JSON。没有事实时只保留规则编号，供旧调用方使用。 */
    public String renderHitsJson(java.util.List<RuleHit> hits) {
        return renderHits(hits);
    }

    /** 申报与预审两步哈希链留痕 */
    public void appendChain(String eventRef, Object declarationSnapshot, PrecheckOpinion opinion, java.util.List<RuleHit> hits) {
        chain.append(eventRef, "DECL_SUBMIT", "submit", eventRef, declarationSnapshot);
        chain.append(eventRef, "DECL_PRECHECK", "precheck", eventRef,
                Map.of("result", opinion.getResult(), "hits", hits));
    }

    /** 查询某场景下某申报单的最新意见单 */
    public PrecheckOpinion opinionLatest(Long declarationId, String scenario) {
        return opinionMapper.selectOne(new LambdaQueryWrapper<PrecheckOpinion>()
                .eq(PrecheckOpinion::getDeclarationId, declarationId)
                .eq(PrecheckOpinion::getScenario, scenario)
                .orderByDesc(PrecheckOpinion::getId)
                .last("LIMIT 1"));
    }

    private String renderHits(java.util.List<RuleHit> hits) {
        try {
            ArrayNode arr = om.createArrayNode();
            Map<String, Rule> ruleIdx = new HashMap<>();
            for (Rule r : ruleMapper.selectList(null)) {
                ruleIdx.put(r.getCode(), r);
            }
            for (RuleHit h : hits) {
                ObjectNode n = arr.addObject();
                n.put("code", h.getCode());
                n.put("name", h.getName());
                n.put("severity", h.getSeverity());
                Rule r = ruleIdx.get(h.getCode());
                n.put("clauseRef", r == null ? "" : r.getClauseRef());
                n.put("advice", ADVICE.getOrDefault(h.getCode(), "请核对相关政策条款。"));
            }
            return om.writeValueAsString(arr);
        } catch (Exception e) {
            log.warn("render precheck hits json failed hits={}", hits.size(), e);
            return "[]";
        }
    }
}

