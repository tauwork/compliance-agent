package com.pcmvp.audit.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.domain.Declaration;
import com.pcmvp.audit.domain.PrecheckOpinion;
import com.pcmvp.audit.domain.RiskEvent;
import com.pcmvp.audit.mapper.DeclarationMapper;
import com.pcmvp.audit.mapper.PrecheckOpinionMapper;
import com.pcmvp.audit.mapper.RiskEventMapper;
import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.AuditVerdict;
import com.pcmvp.rule.model.RuleHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 前置预审服务（链路B核心）：
 * 申报单提交 → 归一化为事实Map（计算 days_since_assessment / deal_discount 等派生字段）
 * → Drools同步评估已发布规则 → 生成预审意见单（红/黄/通过，附条款依据与建议）
 * → 红色意见不阻断提交（MVP无拦截），但"带病提交"生成风险事件
 * → 申报单快照+意见单全部入哈希链留痕（可回放）。
 */
@Service
public class PrecheckService {

    private static final Logger log = LoggerFactory.getLogger(PrecheckService.class);

    private final DeclarationMapper declMapper;
    private final PrecheckOpinionMapper opinionMapper;
    private final RiskEventMapper riskMapper;
    private final AuditEngine engine;
    private final PrecheckSupport support;
    private final HashChainService chain;
    private final MaterialRowWriter materialRows;
    private final ObjectMapper om = new ObjectMapper();

    public PrecheckService(DeclarationMapper declMapper, PrecheckOpinionMapper opinionMapper,
                           RiskEventMapper riskMapper, AuditEngine engine, PrecheckSupport support,
                           HashChainService chain, MaterialRowWriter materialRows) {
        this.declMapper = declMapper;
        this.opinionMapper = opinionMapper;
        this.riskMapper = riskMapper;
        this.engine = engine;
        this.support = support;
        this.chain = chain;
        this.materialRows = materialRows;
    }

    /** 提交申报单并同步预审：返回 {declaration, opinion} */
    @Transactional
    public Map<String, Object> submit(Declaration d) {
        long start = System.currentTimeMillis();
        // 1. 校验与编号
        if (d.getAssetName() == null || d.getAssetName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "资产名称不能为空");
        }
        d.setId(null);
        d.setDeclNo("DECL-" + System.currentTimeMillis());
        if (d.getExemption() == null) d.setExemption(false);
        if (d.getSubmitter() == null || d.getSubmitter().isBlank()) d.setSubmitter("申报人A");
        d.setStatus("submitted");
        d.setCreatedAt(LocalDateTime.now());
        declMapper.insert(d);
        materialRows.save(d.getId(), "asset", d.getMaterialRows(), "asset", null);

        // 2. 归一化事实（含派生字段，供规则DSL消费）
        Map<String, Object> fact = normalize(d);
        fact.putAll(MaterialRowWriter.materialFacts(d.getMaterialRows()));

        // 3. 规则集判定，再用知识库原文组织理由
        AuditVerdict verdict = engine.judgeForm("asset", fact, null);
        List<RuleHit> hits = verdict.hits();

        // 4. 生成预审意见单
        PrecheckOpinion opinion = support.buildOpinion(d.getId(), "asset", verdict, null);

        // 5. 哈希链留痕：申报快照 + 预审意见
        chain.append(d.getDeclNo(), "DECL_SUBMIT", "submit", d.getDeclNo(), d);
        chain.append(d.getDeclNo(), "DECL_PRECHECK", "precheck", d.getDeclNo(),
                Map.of("result", opinion.getResult(), "hits", hits));

        // 6. 带病提交 → 风险事件（幂等：event_ref+rule_code唯一）
        for (RuleHit h : hits) {
            createRiskEvent(d, h);
        }

        log.info("precheck submit scenario=asset declNo={} result={} hits={} cost={}ms",
                d.getDeclNo(), opinion.getResult(), hits.size(), System.currentTimeMillis() - start);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("declaration", d);
        out.put("opinion", opinion);
        out.put("hits", hits);
        return out;
    }

    /** 申报单 → 事实Map：原始字段 + 派生字段（null归一化为空串等） */
    Map<String, Object> normalize(Declaration d) {
        Map<String, Object> f = new HashMap<>();
        f.put("disposal_mode", d.getDisposalMode() == null ? "" : d.getDisposalMode());
        f.put("exemption", Boolean.TRUE.equals(d.getExemption()));
        f.put("book_value", d.getBookValue() == null ? null : d.getBookValue().doubleValue());
        f.put("appraised_value", d.getAppraisedValue() == null ? null : d.getAppraisedValue().doubleValue());
        f.put("listing_price", d.getListingPrice() == null ? null : d.getListingPrice().doubleValue());
        f.put("deal_price", d.getDealPrice() == null ? null : d.getDealPrice().doubleValue());
        f.put("resolution_no", d.getResolutionNo() == null ? "" : d.getResolutionNo().trim());
        if (d.getAssessmentDate() != null) {
            f.put("days_since_assessment", ChronoUnit.DAYS.between(d.getAssessmentDate(), LocalDate.now()));
        }
        if (d.getDealPrice() != null && d.getListingPrice() != null
                && d.getListingPrice().doubleValue() > 0) {
            f.put("deal_discount", d.getDealPrice().doubleValue() / d.getListingPrice().doubleValue());
        }
        return f;
    }

    private void createRiskEvent(Declaration d, RuleHit h) {
        RiskEvent e = new RiskEvent();
        e.setEventRef(d.getDeclNo());
        e.setRuleCode(h.getCode());
        e.setRuleName(h.getName());
        e.setSeverity(h.getSeverity());
        e.setSummary(d.getAssetName() + "：" + h.getName());
        try {
            e.setDetail(om.writeValueAsString(normalize(d)));
        } catch (Exception ex) {
            log.warn("serialize risk detail failed declNo={} rule={}", d.getDeclNo(), h.getCode(), ex);
            e.setDetail("{}");
        }
        e.setStatus("new");
        e.setCreatedAt(LocalDateTime.now());
        // 幂等：同(申报单,规则)不重复建
        Long exists = riskMapper.selectCount(new LambdaQueryWrapper<RiskEvent>()
                .eq(RiskEvent::getEventRef, e.getEventRef())
                .eq(RiskEvent::getRuleCode, e.getRuleCode()));
        if (exists == 0) {
            riskMapper.insert(e);
            chain.append(d.getDeclNo(), "RISK_EVENT", "create", e.getId() == null ? d.getDeclNo() : String.valueOf(e.getId()),
                    Map.of("rule", h.getCode(), "severity", h.getSeverity()));
        }
    }

    public PrecheckOpinion opinionOf(Long declarationId) {
        PrecheckOpinion op = opinionMapper.selectOne(new LambdaQueryWrapper<PrecheckOpinion>()
                .eq(PrecheckOpinion::getDeclarationId, declarationId)
                .eq(PrecheckOpinion::getScenario, "asset")
                .orderByDesc(PrecheckOpinion::getId)
                .last("LIMIT 1"));
        if (op == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "预审意见单不存在");
        return op;
    }

    public List<Declaration> declarations() {
        return declMapper.selectList(new LambdaQueryWrapper<Declaration>().orderByDesc(Declaration::getId));
    }

    public Declaration declaration(Long id) {
        Declaration d = declMapper.selectById(id);
        if (d == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "申报单不存在");
        return d;
    }
}
