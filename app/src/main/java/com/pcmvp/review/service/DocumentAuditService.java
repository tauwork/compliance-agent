package com.pcmvp.review.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.audit.review.AuditEngine;
import com.pcmvp.audit.review.AuditVerdict;
import com.pcmvp.audit.review.ReviewScope;
import com.pcmvp.review.domain.BizDocument;
import com.pcmvp.review.domain.DocumentLibrary;
import com.pcmvp.review.domain.ReviewRecord;
import com.pcmvp.review.mapper.BizDocumentMapper;
import com.pcmvp.review.mapper.ReviewRecordMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.service.DroolsEvalService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 业务单据审核：本体库对齐字段，规则集判定，知识库在判定后组织理由。
 * 附件不参与判定。
 */
@Service
public class DocumentAuditService {

    private final BizDocumentMapper documents;
    private final ReviewRecordMapper records;
    private final ReviewScenarioService scenarios;
    private final DocumentCatalogService catalog;
    private final DroolsEvalService rules;
    private final AuditEngine engine;
    private final JdbcTemplate jdbc;
    private final ObjectMapper om = new ObjectMapper();

    public DocumentAuditService(BizDocumentMapper documents, ReviewRecordMapper records,
                                ReviewScenarioService scenarios, DocumentCatalogService catalog,
                                DroolsEvalService rules, AuditEngine engine, JdbcTemplate jdbc) {
        this.documents = documents;
        this.records = records;
        this.scenarios = scenarios;
        this.catalog = catalog;
        this.rules = rules;
        this.engine = engine;
        this.jdbc = jdbc;
    }

    @Transactional
    public List<Map<String, Object>> audit(long documentId) {
        BizDocument doc = documents.selectById(documentId);
        if (doc == null) {
            throw new IllegalArgumentException("单据不存在");
        }
        String business = businessOf(doc);
        String text = doc.getReviewText() == null ? "" : doc.getReviewText();
        List<Map<String, Object>> matched = scenarios.matching(doc.getLibraryId());
        List<Map<String, Object>> out = new ArrayList<>();
        if (business == null) {
            out.add(save(doc, null, "单据没有业务类型，无法审核", "UNCONFIGURED", List.of(), List.of()));
            return out;
        }
        if (matched.isEmpty()) {
            out.add(one(doc, text, business, ReviewScope.legacy(business), "未匹配审核场景", List.of()));
            return out;
        }
        for (Map<String, Object> scenario : matched) {
            ReviewScope scope = new ReviewScope(business, String.valueOf(scenario.get("name")),
                    longs(scenario.get("ruleSetIds")), new LinkedHashSet<>(longs(scenario.get("libraryIds"))));
            List<String> coverage = coverage(longs(scenario.get("ontologyLibraryIds")), business, scope);
            out.add(one(doc, text, business, scope, String.valueOf(scenario.get("name")), coverage));
        }
        return out;
    }

    private Map<String, Object> one(BizDocument doc, String text, String business, ReviewScope scope,
                                    String scenarioName, List<String> coverage) {
        List<Long> setIds = scope.usesRuleSets() ? scope.ruleSetIds() : null;
        List<Rule> selected = rules.selectRules(business, setIds);
        Set<String> fields = new LinkedHashSet<>();
        for (Rule rule : selected) {
            fields.addAll(rules.missingFields(rule, Map.of()));
        }
        Map<String, Object> fact = extract(text, fields);
        derive(fact);
        AuditVerdict verdict = engine.judgeText(business, fact, scope, coverage);
        String summary = scenarioName + "：" + label(verdict.result());
        return save(doc, scenarioName, summary, verdict.result(), readHits(verdict.hitsJson()), verdict.coverage());
    }

    private Map<String, Object> save(BizDocument doc, String scenarioName, String summary, String result,
                                     List<Map<String, Object>> hits, List<String> coverage) {
        ReviewRecord row = new ReviewRecord();
        row.setDocumentId(doc.getId());
        row.setReviewType("document");
        row.setResult(result);
        row.setSummary(trim(summary + detail(hits, coverage), 1000));
        row.setSourceRef("document:" + doc.getId() + ":" + System.nanoTime());
        row.setCreatedAt(LocalDateTime.now());
        records.insert(row);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("scenarioName", scenarioName);
        view.put("result", result);
        view.put("hits", hits);
        view.put("coverage", coverage);
        view.put("filesIncluded", false);
        view.put("recordId", row.getId());
        return view;
    }

    private List<String> coverage(List<Long> ontologyIds, String business, ReviewScope scope) {
        if (ontologyIds.isEmpty()) return List.of();
        String marks = String.join(",", ontologyIds.stream().map(id -> "?").toList());
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT o.description, cp.bind_fields AS fields FROM ontology_placement op "
                        + "JOIN obligation o ON o.id = op.obligation_id "
                        + "LEFT JOIN control_point cp ON cp.obligation_id = o.id "
                        + "WHERE op.library_id IN (" + marks + ")",
                ontologyIds.toArray());
        List<Long> setIds = scope.usesRuleSets() ? scope.ruleSetIds() : null;
        Set<String> ruleFields = new LinkedHashSet<>();
        for (Rule rule : rules.selectRules(business, setIds)) {
            ruleFields.addAll(rules.missingFields(rule, Map.of()));
        }
        List<String> notes = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String fields = row.get("fields") == null ? "" : row.get("fields").toString().trim();
            if (fields.isEmpty() || row.get("description") == null) continue;
            boolean covered = false;
            for (String field : fields.split("[,、]")) {
                if (ruleFields.contains(field.trim())) covered = true;
            }
            if (!covered) {
                notes.add("该义务尚未形成可执行规则：" + row.get("description"));
            }
        }
        return notes;
    }

    private Map<String, Object> extract(String text, Set<String> fields) {
        Map<String, Object> fact = new LinkedHashMap<>();
        Set<String> wanted = new LinkedHashSet<>(fields);
        if (wanted.contains("days_since_assessment")) wanted.add("assessment_date");
        if (wanted.contains("deal_discount")) {
            wanted.add("deal_price");
            wanted.add("listing_price");
        }
        for (String field : wanted) {
            Object value = pull(text, field);
            if (value != null) fact.put(field, value);
        }
        return fact;
    }

    private void derive(Map<String, Object> fact) {
        if (fact.get("assessment_date") instanceof String date && !date.isBlank()) {
            fact.put("days_since_assessment", ChronoUnit.DAYS.between(LocalDate.parse(date), LocalDate.now()));
        }
        if (fact.get("deal_price") instanceof Number deal && fact.get("listing_price") instanceof Number listing
                && listing.doubleValue() > 0) {
            fact.put("deal_discount", deal.doubleValue() / listing.doubleValue());
        }
    }

    private Object pull(String text, String field) {
        return switch (field) {
            case "disposal_mode" -> textAfter(text, "处置方式");
            case "pricing_mode" -> textAfter(text, "定价方式", "计价方式");
            case "book_value" -> numberAfter(text, "账面价值");
            case "appraised_value" -> numberAfter(text, "评估值");
            case "listing_price" -> numberAfter(text, "挂牌价", "拟挂牌价");
            case "deal_price" -> numberAfter(text, "成交价");
            case "balance_ratio" -> ratioAfter(text, "余额占净资产", "担保余额");
            case "guarantee_amount" -> numberAfter(text, "担保金额");
            case "lease_term_months" -> numberAfter(text, "租期");
            case "monthly_rent" -> numberAfter(text, "租金");
            case "market_rent_ref" -> numberAfter(text, "市场参考租金", "市场参考");
            case "deposit_amount" -> numberAfter(text, "押金", "履约保证金", "保证金");
            case "rent_arrears" -> numberAfter(text, "拖欠租金", "欠租", "租金欠缴");
            case "guaranteeee_rating" -> textAfter(text, "评级", "被担保方评级");
            case "resolution_no" -> blank(textAfter(text, "决议编号", "决议文号", "决策决议编号"));
            case "assessment_date" -> dateAfter(text, "评估基准日");
            case "exemption" -> flag(text, "豁免", "无", "否", "符合");
            case "is_holding_sub" -> flag(text, "控股子企业", "否", "是", "是");
            case "counter_guarantee" -> flag(text, "反担保", "未落实", "已落实", "已落实");
            case "is_renewal" -> flag(text, "续签", "否", "是", "是");
            default -> null;
        };
    }

    private String businessOf(BizDocument doc) {
        if (doc.getScenario() != null && !doc.getScenario().isBlank()) return doc.getScenario();
        if (doc.getLibraryId() == null) return null;
        DocumentLibrary library = catalog.requireLibrary(doc.getLibraryId());
        return library.getScenario();
    }

    private static String textAfter(String text, String... labels) {
        for (String label : labels) {
            Matcher matcher = Pattern.compile(label + "\\s*[:：]\\s*([^；;\\n]+)").matcher(text);
            if (matcher.find()) return matcher.group(1).trim();
        }
        return null;
    }

    private static Double numberAfter(String text, String... labels) {
        String raw = textAfter(text, labels);
        if (raw == null) return null;
        Matcher matcher = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(raw.replace(",", ""));
        if (!matcher.find()) return null;
        return Double.valueOf(matcher.group(1));
    }

    private static Double ratioAfter(String text, String... labels) {
        String raw = textAfter(text, labels);
        if (raw == null) return null;
        Matcher percent = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*%").matcher(raw);
        if (percent.find()) return Double.valueOf(percent.group(1)) / 100d;
        Matcher number = Pattern.compile("(-?\\d+(?:\\.\\d+)?)").matcher(raw);
        return number.find() ? Double.valueOf(number.group(1)) : null;
    }

    private static String dateAfter(String text, String label) {
        String raw = textAfter(text, label);
        if (raw == null) return null;
        Matcher matcher = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})").matcher(raw);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Boolean flag(String text, String label, String noWord, String yesWord, String yesHint) {
        String raw = textAfter(text, label);
        if (raw == null) return null;
        if (raw.contains(noWord)) return false;
        if (raw.contains(yesWord) || raw.contains(yesHint)) return true;
        return null;
    }

    private static String blank(String raw) {
        if (raw == null) return null;
        if (raw.equals("无") || raw.equals("未填") || raw.equals("—") || raw.equals("-")) return "";
        return raw;
    }

    private static String label(String result) {
        return switch (result) {
            case "RED" -> "红";
            case "YELLOW" -> "黄";
            case "PASS" -> "绿";
            case "UNDETERMINED" -> "无法判定";
            default -> "未配置可执行规则";
        };
    }

    private static String detail(List<Map<String, Object>> hits, List<String> coverage) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> hit : hits) {
            if (!"hit".equals(hit.get("status"))) continue;
            sb.append(" ").append(hit.get("code")).append(" ").append(hit.get("advice"));
        }
        for (String note : coverage) sb.append(" ").append(note);
        return sb.toString();
    }

    private List<Map<String, Object>> readHits(String json) {
        try {
            return om.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String trim(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    @SuppressWarnings("unchecked")
    private static List<Long> longs(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<Long> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Number number) out.add(number.longValue());
        }
        return out;
    }
}
