package com.pcmvp.rule.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.mapper.RuleMapper;
import com.pcmvp.rule.model.LeaseSegment;
import com.pcmvp.rule.model.MaterialChecklistItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 申报材料核对模板聚合服务（阶段 2 预填来源）：
 * 解析 published 规则 dsl 中 field=declaration_material 的条件，按 value（材料名）/content（应写明内容）
 * 聚合出 distinct 材料行清单。申报单「材料核对」区块按此模板预填，提交人只做勾选，不手工录入材料名。
 *
 * 通用性约束：不识别政策号、不识别条款号、无材料词表——一切材料名都来自规则数据本身。
 */
@Service
public class MaterialChecklistService {

    private static final Logger log = LoggerFactory.getLogger(MaterialChecklistService.class);
    private static final String MATERIAL_FIELD = "declaration_material";

    private final RuleMapper ruleMapper;
    private final ObjectMapper om = new ObjectMapper();

    public MaterialChecklistService(RuleMapper ruleMapper) {
        this.ruleMapper = ruleMapper;
    }

    /**
     * 指定场景的材料核对模板。生产口径只聚合 published；
     * includeDrafts=true 额外聚合 draft（source=draft 标注），仅供预发/演示验收。
     * <p>租赁场景只聚合同条线的材料要求：集体申报不会看到政府合同内容要求。
     */
    public List<MaterialChecklistItem> materialChecklist(String scenario, boolean includeDrafts, String leaseSegment) {
        if (scenario == null || scenario.isBlank()) {
            return List.of();
        }
        LambdaQueryWrapper<Rule> query = new LambdaQueryWrapper<Rule>()
                .eq(Rule::getEnabled, true)
                .and(w -> w.eq(Rule::getEffective, true).or().isNull(Rule::getEffective))
                .isNull(Rule::getMergedInto)
                .eq(Rule::getScenario, scenario);
        if (includeDrafts) {
            query.in(Rule::getStatus, List.of("published", "draft"));
        } else {
            query.eq(Rule::getStatus, "published");
        }
        if (LeaseSegment.isLease(scenario)) {
            if (leaseSegment == null || leaseSegment.isBlank()) {
                return List.of();
            }
            query.eq(Rule::getLeaseSegment, leaseSegment);
        }
        return aggregate(ruleMapper.selectList(query));
    }

    /** 纯聚合逻辑（包级可见，便于单测）：坏 dsl 跳过不抛，聚合是读接口，不允许因单条脏数据失败。 */
    List<MaterialChecklistItem> aggregate(List<Rule> rules) {
        Map<String, Row> rows = new LinkedHashMap<>();
        if (rules == null) {
            return List.of();
        }
        for (Rule rule : rules) {
            if (Boolean.FALSE.equals(rule.getEffective()) || rule.getMergedInto() != null) {
                continue;
            }
            if (rule.getDsl() == null || rule.getDsl().isBlank()) {
                continue;
            }
            List<Map<String, Object>> conds;
            try {
                conds = om.readValue(rule.getDsl(), new TypeReference<List<Map<String, Object>>>() {});
            } catch (Exception e) {
                log.warn("material checklist: rule dsl unparsable, skipped code={}", rule.getCode());
                continue;
            }
            List<Map<String, Object>> materialConds = conds.stream()
                    .filter(c -> MATERIAL_FIELD.equals(String.valueOf(c.get("field"))))
                    .toList();
            if (materialConds.isEmpty()) {
                continue;
            }
            boolean conditional = conds.size() > materialConds.size();
            String source = "published".equals(rule.getStatus()) ? "published" : "draft";
            for (Map<String, Object> c : materialConds) {
                String op = String.valueOf(c.get("op"));
                if (!"submitted".equals(op) && !"stated".equals(op)) {
                    log.warn("material checklist: unknown op {}, skipped rule={}", op, rule.getCode());
                    continue;
                }
                String name = text(c.get("value"));
                if (name.isBlank()) {
                    log.warn("material checklist: declaration_material condition missing value, skipped rule={}", rule.getCode());
                    continue;
                }
                Row row = rows.computeIfAbsent(name, Row::new);
                if ("published".equals(source)) {
                    row.source = "published";
                }
                if (!conditional) {
                    row.required = true;
                }
                if ("stated".equals(op)) {
                    String content = text(c.get("content"));
                    if (content.isBlank()) {
                        log.warn("material checklist: stated condition missing content, skipped rule={}", rule.getCode());
                        continue;
                    }
                    row.contents.add(content);
                }
            }
        }
        List<MaterialChecklistItem> out = new ArrayList<>();
        for (Row row : rows.values()) {
            out.add(new MaterialChecklistItem(row.name, row.required, List.copyOf(row.contents), row.source));
        }
        return out;
    }

    private static String text(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static final class Row {
        String name;
        boolean required = false;
        String source = "draft";
        LinkedHashSet<String> contents = new LinkedHashSet<>();

        Row(String name) {
            this.name = name;
        }
    }
}
