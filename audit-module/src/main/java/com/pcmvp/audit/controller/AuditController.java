package com.pcmvp.audit.controller;

import com.pcmvp.audit.domain.Declaration;
import com.pcmvp.audit.domain.InspectionRun;
import com.pcmvp.audit.domain.PrecheckOpinion;
import com.pcmvp.audit.review.DocumentReviewSink;
import com.pcmvp.audit.review.PrecheckConversationSink;
import com.pcmvp.audit.service.AuditLogQueryService;
import com.pcmvp.audit.service.HashChainService;
import com.pcmvp.audit.service.PrecheckService;
import com.pcmvp.audit.service.RiskEventService;
import com.pcmvp.audit.service.StatsService;
import com.pcmvp.audit.domain.RiskEvent;
import com.pcmvp.rule.model.RuleHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 合规运行入口：前置预审 / 申报单 / 风险事件 / 驾驶舱统计 / 哈希链校验 */
@RestController
public class AuditController {

    private static final Logger log = LoggerFactory.getLogger(AuditController.class);

    private final PrecheckService precheckService;
    private final RiskEventService riskEventService;
    private final StatsService statsService;
    private final HashChainService chainService;
    private final AuditLogQueryService auditLogQueryService;
    private final com.pcmvp.audit.service.InspectionService inspectionService;
    private final ObjectProvider<DocumentReviewSink> reviewSink;
    private final ObjectProvider<PrecheckConversationSink> conversationSink;

    public AuditController(PrecheckService precheckService, RiskEventService riskEventService,
                           StatsService statsService, HashChainService chainService,
                           AuditLogQueryService auditLogQueryService,
                           com.pcmvp.audit.service.GuaranteePrecheckService guaranteePrecheckService,
                           com.pcmvp.audit.service.LeasePrecheckService leasePrecheckService,
                           com.pcmvp.audit.service.InspectionService inspectionService,
                           ObjectProvider<DocumentReviewSink> reviewSink,
                           ObjectProvider<PrecheckConversationSink> conversationSink) {
        this.precheckService = precheckService;
        this.riskEventService = riskEventService;
        this.statsService = statsService;
        this.chainService = chainService;
        this.auditLogQueryService = auditLogQueryService;
        this.guaranteePrecheckService = guaranteePrecheckService;
        this.leasePrecheckService = leasePrecheckService;
        this.inspectionService = inspectionService;
        this.reviewSink = reviewSink;
        this.conversationSink = conversationSink;
    }

    /** 提交资产处置申报单并同步预审（返回申报单+意见单+命中明细） */
    @PostMapping("/api/precheck")
    public Map<String, Object> submit(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                      @RequestParam(required = false) Long conversationId,
                                      @RequestParam(required = false) Boolean recordHistory,
                                      @RequestBody Declaration d) {
        Map<String, Object> out = precheckService.submit(d);
        recordPrecheck(out, "asset", d.getAssetName(),
                "资产处置申报。处置方式：" + text(d.getDisposalMode()) + "；决议文号：" + text(d.getResolutionNo()));
        if (conversationId != null || Boolean.TRUE.equals(recordHistory)) {
            recordConversation(out, userId, conversationId, "asset", d.getAssetName(), d);
        }
        return out;
    }

    // ============ 场景A：对外担保 ============

    private final com.pcmvp.audit.service.GuaranteePrecheckService guaranteePrecheckService;
    private final com.pcmvp.audit.service.LeasePrecheckService leasePrecheckService;

    @PostMapping("/api/precheck/guarantee")
    public Map<String, Object> submitGuarantee(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                               @RequestParam(required = false) Long conversationId,
                                               @RequestParam(required = false) Boolean recordHistory,
                                               @RequestBody com.pcmvp.audit.domain.GuaranteeDeclaration d) {
        Map<String, Object> out = guaranteePrecheckService.submit(d);
        recordPrecheck(out, "guarantee", d.getGuaranteeee(),
                "对外担保申报。担保人：" + text(d.getGuarantor()) + "；被担保人：" + text(d.getGuaranteeee()));
        if (conversationId != null || Boolean.TRUE.equals(recordHistory)) {
            recordConversation(out, userId, conversationId, "guarantee", d.getGuaranteeee(), d);
        }
        return out;
    }

    @GetMapping("/api/precheck/guarantee/{declarationId}/opinion")
    public PrecheckOpinion guaranteeOpinion(@PathVariable Long declarationId) {
        return guaranteePrecheckService.opinionOf(declarationId);
    }

    @GetMapping("/api/guarantee-declarations")
    public List<com.pcmvp.audit.domain.GuaranteeDeclaration> guaranteeDeclarations() {
        return guaranteePrecheckService.declarations();
    }

    // ============ 场景C：资产租赁 ============

    @PostMapping("/api/precheck/lease")
    public Map<String, Object> submitLease(@RequestHeader(value = "X-User-Id", required = false) Long userId,
                                           @RequestParam(required = false) Long conversationId,
                                           @RequestParam(required = false) Boolean recordHistory,
                                           @RequestBody com.pcmvp.audit.domain.LeaseDeclaration d) {
        Map<String, Object> out = leasePrecheckService.submit(d);
        recordPrecheck(out, "lease", d.getAssetName(),
                "资产租赁申报。招租方式：" + text(d.getLeaseMethod()) + "；租期（月）：" + (d.getLeaseTermMonths() == null ? "未填" : d.getLeaseTermMonths()));
        if (conversationId != null || Boolean.TRUE.equals(recordHistory)) {
            recordConversation(out, userId, conversationId, "lease", d.getAssetName(), d);
        }
        return out;
    }

    @GetMapping("/api/precheck/lease/{declarationId}/opinion")
    public PrecheckOpinion leaseOpinion(@PathVariable Long declarationId) {
        return leasePrecheckService.opinionOf(declarationId);
    }

    @GetMapping("/api/lease-declarations")
    public List<com.pcmvp.audit.domain.LeaseDeclaration> leaseDeclarations() {
        return leasePrecheckService.declarations();
    }

    @GetMapping("/api/precheck/{declarationId}/opinion")
    public PrecheckOpinion opinion(@PathVariable Long declarationId) {
        return precheckService.opinionOf(declarationId);
    }

    @GetMapping("/api/declarations")
    public List<Declaration> declarations() {
        return precheckService.declarations();
    }

    @GetMapping("/api/declarations/{id}")
    public Declaration declaration(@PathVariable Long id) {
        return precheckService.declaration(id);
    }

    @GetMapping("/api/risk-events")
    public List<RiskEvent> riskEvents(@RequestParam(required = false) String status,
                                      @RequestParam(required = false) String severity,
                                      @RequestParam(required = false) String leaseSegment) {
        return riskEventService.list(status, severity, leaseSegment);
    }

    @GetMapping("/api/risk-events/{id}")
    public RiskEvent riskEvent(@PathVariable Long id) {
        RiskEvent e = riskEventService.get(id);
        if (e == null) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "风险事件不存在");
        return e;
    }

    @PutMapping("/api/risk-events/{id}/status")
    public void updateRiskStatus(@PathVariable Long id, @RequestParam String status) {
        riskEventService.updateStatus(id, status);
    }

    @GetMapping("/api/stats/overview")
    public Map<String, Object> overview() {
        return statsService.overview();
    }

    /** 三场景最近申报，附真实预审结论 */
    @GetMapping("/api/precheck/feed")
    public List<Map<String, Object>> precheckFeed() {
        return statsService.feed();
    }

    /** 全量巡检：扫描已入库申报。scenario=all/asset/guarantee/lease；leaseSegment 限定租赁条线 */
    @PostMapping("/api/inspections")
    public Map<String, Object> inspect(@RequestParam(defaultValue = "all") String scenario,
                                       @RequestParam(required = false) String leaseSegment) {
        Map<String, Object> out = inspectionService.run(scenario, leaseSegment);
        recordStockScan(out);
        return out;
    }

    @GetMapping("/api/inspections")
    public List<com.pcmvp.audit.domain.InspectionRun> inspections() {
        return inspectionService.list();
    }

    @GetMapping("/api/inspections/{id}")
    public Map<String, Object> inspection(@PathVariable Long id) {
        return inspectionService.detail(id);
    }

    /** 哈希链全链校验（演示防篡改能力） */
    @GetMapping("/api/audit/chain/verify")
    public Map<String, Object> verifyChain() {
        return chainService.verifyChain();
    }

    /**
     * 审计日志只读分页查询。时间格式与前端 date-picker 保持一致：yyyy-MM-dd HH:mm:ss。
     * <p>keyword 只匹配 payload（原因、标题、政策 ID 等事实快照）。
     */
    @GetMapping("/api/audit/logs")
    public Map<String, Object> auditLogs(
            @RequestParam(required = false) String bizType,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String entityRef,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime from,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return auditLogQueryService.page(bizType, action, entityRef, keyword, from, to, page, size);
    }

    private void recordPrecheck(Map<String, Object> out, String scenario, String name, String reviewText) {
        try {
            DocumentReviewSink sink = reviewSink.getIfAvailable();
            if (sink == null || out == null) return;
            Object opinion = out.get("opinion");
            if (!(opinion instanceof PrecheckOpinion op) || op.getId() == null) return;
            Object decl = out.get("declaration");
            String declNo = declNoOf(decl);
            if (declNo == null) return;
            sink.record("precheck", declNo, name, scenario, reviewText, op.getResult(),
                    summarize(out.get("hits")), "precheck:" + scenario + ":" + op.getId(), decisionViewJson(out.get("decisionView")));
        } catch (RuntimeException ex) {
            log.warn("预审写入审核记录失败: {}", ex.getMessage());
        }
    }

    /** 把本单表单快照和预审结果写入 AI 工作台会话；失败不影响预审主流程 */
    private void recordConversation(Map<String, Object> out, Long userId, Long conversationId,
                                    String scenario, String name, Object form) {
        if (out == null) return;
        try {
            PrecheckConversationSink sink = conversationSink.getIfAvailable();
            if (sink == null) return;
            Long convId = sink.record(userId, conversationId, scenario, name, form, out);
            if (convId != null) out.put("conversationId", convId);
        } catch (RuntimeException ex) {
            log.warn("预审写入工作台会话失败: {}", ex.getMessage());
        }
    }

    private void recordStockScan(Map<String, Object> out) {
        try {
            DocumentReviewSink sink = reviewSink.getIfAvailable();
            if (sink == null || out == null) return;
            Object runObj = out.get("run");
            if (!(runObj instanceof InspectionRun run) || run.getId() == null) return;
            Object findings = out.get("findings");
            if (!(findings instanceof List<?> list)) return;
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> finding)) continue;
                String declNo = text(finding.get("declNo"));
                if ("未填".equals(declNo)) continue;
                String subject = text(finding.get("subject"));
                String scenario = text(finding.get("scenario"));
                sink.record("stock_scan", declNo, "未填".equals(subject) ? declNo : subject, scenario,
                        "存量扫描。对象：" + subject,
                        text(finding.get("result")),
                        summarize(finding.get("hits")),
                        "stock:" + run.getId() + ":" + scenario + ":" + declNo, null);
            }
        } catch (RuntimeException ex) {
            log.warn("存量扫描写入审核记录失败: {}", ex.getMessage());
        }
    }

    private static String declNoOf(Object decl) {
        if (decl instanceof Declaration d) return d.getDeclNo();
        if (decl instanceof com.pcmvp.audit.domain.GuaranteeDeclaration d) return d.getDeclNo();
        if (decl instanceof com.pcmvp.audit.domain.LeaseDeclaration d) return d.getDeclNo();
        return null;
    }

    private static String summarize(Object hits) {
        if (!(hits instanceof List<?> list) || list.isEmpty()) return "未命中规则";
        StringBuilder sb = new StringBuilder("命中 ").append(list.size()).append(" 条");
        int shown = 0;
        for (Object item : list) {
            if (shown >= 5) break;
            String code = null;
            String severity = null;
            if (item instanceof RuleHit hit) {
                code = hit.getCode();
                severity = hit.getSeverity();
            } else if (item instanceof Map<?, ?> map) {
                code = map.get("code") == null ? null : String.valueOf(map.get("code"));
                severity = map.get("severity") == null ? null : String.valueOf(map.get("severity"));
            }
            if (code == null || code.isBlank()) continue;
            sb.append("；").append(code);
            if (severity != null && !severity.isBlank()) sb.append(" ").append(severity);
            shown++;
        }
        return sb.toString();
    }

    private static String text(Object value) {
        if (value == null) return "未填";
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? "未填" : s;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper DV_JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** 判定视图存档为 JSON；没有视图或序列化失败时返回 null，记录照常落库。 */
    private static String decisionViewJson(Object view) {
        if (view == null) return null;
        try {
            return DV_JSON.writeValueAsString(view);
        } catch (Exception e) {
            return null;
        }
    }
}
