package com.pcmvp.policy.structure.semantic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pcmvp.policy.domain.ClauseItem;
import com.pcmvp.policy.structure.parser.DocumentNode;
import com.pcmvp.rule.domain.Rule;
import com.pcmvp.rule.domain.RuleVersion;
import com.pcmvp.rule.service.RuleVersionSelector;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaseSemanticAnalyzerTest {

    private final LeaseSemanticAnalyzer analyzer =
            new LeaseSemanticAnalyzer(new SemanticLexiconRegistry("classpath:semantic-roles.yml"));
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void provisoDoesNotSwallowPermission() {
        SemanticResult result = analyzer.analyze(List.of(node(16, "n", null, DocumentNode.ITEM,
                "经公开招租只有一个符合条件的报名者，可以采取协议租赁方式，但租金标准不得低于原招租底价。")));
        assertEquals(LeaseSemanticAnalyzer.PERMISSION, result.roles().get(0).role());
        assertTrue(result.norms().stream().anyMatch(n -> LeaseSemanticAnalyzer.PERMISSION.equals(n.modality())
                && n.evidenceText().contains("可以采取协议租赁")));
        assertTrue(result.norms().stream().anyMatch(n -> LeaseSemanticAnalyzer.PROHIBITION.equals(n.modality())
                && n.evidenceText().contains("不得低于原招租底价")
                && !n.evidenceText().contains("可以采取")));
        assertTrue(result.rules().stream().noneMatch(r -> RuleCandidate.FACT.equals(r.kind())));
        assertTrue(result.rules().stream().anyMatch(r -> "DIRECT_AGREEMENT_LAWFUL".equals(r.predicateCode())));
    }

    @Test
    void textContainsAnyBindsDirectAgreementAndChildInheritsParentTrigger() {
        SemanticResult result = analyzer.analyze(List.of(
                node(16, "p", null, DocumentNode.PARAGRAPH, "符合下列情形之一的，可以采取直接协议方式："),
                node(16, "c", "p", DocumentNode.ITEM, "（一）只有1个符合条件的意向承租人；")));
        assertTrue(result.rules().stream().anyMatch(r -> "c".equals(r.nodeKey())
                && "DIRECT_AGREEMENT_LAWFUL".equals(r.predicateCode())));
    }

    @Test
    void textContainsAnyBindsSingleSourceWithParentTrigger() {
        SemanticResult result = analyzer.analyze(List.of(
                node(16, "p2", null, DocumentNode.PARAGRAPH, "符合下列情形之一的，可以采取单一来源谈判方式："),
                node(16, "c2", "p2", DocumentNode.ITEM, "（一）符合适用情形的；")));
        assertTrue(result.rules().stream().anyMatch(r -> "c2".equals(r.nodeKey())
                && "SINGLE_SOURCE_LAWFUL".equals(r.predicateCode())));
    }

    @Test
    void directAgreementWithoutColonStillBindsFollowingItems() {
        SemanticResult result = analyzer.analyze(List.of(
                node(3, "p", null, DocumentNode.PARAGRAPH,
                        "公司对外出租集体资产有以下情形之一的，可以采用直接协议方式。公司应当报送街道备案。"),
                node(3, "c1", null, DocumentNode.ITEM, "用于党政机关及其派出机构承租的；")));
        assertTrue(result.rules().stream().anyMatch(rule -> "c1".equals(rule.nodeKey())
                && "DIRECT_AGREEMENT_LAWFUL".equals(rule.predicateCode())));
        RoleAssignment child = result.roles().stream()
                .filter(role -> "c1".equals(role.nodeKey())).findFirst().orElseThrow();
        assertEquals(LeaseSemanticAnalyzer.PERMISSION, child.role());
    }

    @Test
    void approvalWordInsideSingleSourceCaseJoinsTheException() {
        SemanticResult result = analyzer.analyze(List.of(
                node(3, "p", null, DocumentNode.PARAGRAPH,
                        "有以下情形之一的，可以通过公共资源交易平台直接采用单一来源谈判方式进行："),
                node(3, "c", "p", DocumentNode.ITEM,
                        "土地整备单元规划已审批通过的，且由项目实施主体承租的；")));
        assertTrue(result.rules().stream().anyMatch(rule -> "c".equals(rule.nodeKey())
                && "SINGLE_SOURCE_LAWFUL".equals(rule.predicateCode())));
        RoleAssignment child = result.roles().stream()
                .filter(role -> "c".equals(role.nodeKey())).findFirst().orElseThrow();
        assertEquals(LeaseSemanticAnalyzer.PERMISSION, child.role());
    }

    @Test
    void inclusiveButNotLimitedDoesNotPaintChildrenOpenList() {
        SemanticResult result = analyzer.analyze(List.of(
                node(4, "p", null, DocumentNode.PARAGRAPH, "续约审核内容包括但不限于："),
                node(4, "c", "p", DocumentNode.ITEM, "承租人履约情况；")));
        assertFalse(LeaseSemanticAnalyzer.OPEN_LIST.equals(result.roles().get(0).role()));
        assertFalse(LeaseSemanticAnalyzer.OPEN_LIST.equals(result.roles().get(1).role()));
    }

    @Test
    void inclusiveListIsNotAProviso() {
        SemanticResult result = analyzer.analyze(List.of(node(16, "n", null, DocumentNode.PARAGRAPH,
                "物业租赁合同的内容应包括但不限于下列条款：")));
        assertEquals(LeaseSemanticAnalyzer.CONDITION, result.roles().get(0).role());
        assertTrue(result.norms().isEmpty());
        assertTrue(result.rules().isEmpty());
    }

    @Test
    void filingParagraphIsObligationNotProcedure() {
        SemanticResult result = analyzer.analyze(List.of(node(16, "n", null, DocumentNode.PARAGRAPH,
                "采取评估方式确定出租底价的，评估报告应报财政部门备案。")));
        assertEquals(LeaseSemanticAnalyzer.OBLIGATION, result.roles().get(0).role());
        assertEquals(1, result.norms().size());
        assertEquals("fiscal_filing_no", result.rules().get(0).field());
        assertEquals("", result.rules().get(0).value());
        NormRecord norm = result.norms().get(0);
        assertEquals(norm.evidenceText(), "n".equals(norm.nodeKey())
                ? result.norms().get(0).evidenceText() : "");
        assertTrue(norm.evidenceCharStart() >= 0);
        assertTrue(norm.evidenceCharEnd() <= "采取评估方式确定出租底价的，评估报告应报财政部门备案。".length());
        assertEquals("采取评估方式确定出租底价的，评估报告应报财政部门备案。".substring(
                norm.evidenceCharStart(), norm.evidenceCharEnd()), norm.evidenceText());
    }

    @Test
    void plainTextIsNotDefaultedToObligation() {
        SemanticResult result = analyzer.analyze(List.of(node(16, "n", null, DocumentNode.PARAGRAPH,
                "具体表格样式见文末所附的填写说明供经办人对照。")));
        assertEquals(LeaseSemanticAnalyzer.UNRESOLVED, result.roles().get(0).role());
        assertTrue(result.norms().isEmpty());
    }

    @Test
    void unresolvedReasonCitesDocumentMetaSignal() {
        SemanticResult result = analyzer.analyze(List.of(node(19, "n", null, DocumentNode.PARAGRAPH,
                "本指导意见自印发之日起施行。")));
        RoleAssignment role = result.roles().get(0);
        assertEquals(LeaseSemanticAnalyzer.UNRESOLVED, role.role());
        assertTrue(role.reason().contains("施行"), "识别依据应引用命中的公文信号词: " + role.reason());
        assertFalse(role.reason().equals("无角色信号，不默认成义务"), "不应退回固定模板句");
    }

    @Test
    void unresolvedReasonQuotesOriginalTextWhenNoSignal() {
        SemanticResult result = analyzer.analyze(List.of(node(19, "n", null, DocumentNode.PARAGRAPH,
                "具体表格样式见文末所附的填写说明供经办人对照，模板填写请参照附件。")));
        RoleAssignment role = result.roles().get(0);
        assertEquals(LeaseSemanticAnalyzer.UNRESOLVED, role.role());
        assertTrue(role.reason().contains("具体表格样式"), "无信号时识别依据应引用原文开头: " + role.reason());
    }

    @Test
    void handGoldMeetsPhase2SampleGate() throws Exception {
        Path path = Path.of("docs/phase2/gold/annotations-role.jsonl");
        if (!Files.exists(path)) {
            path = Path.of("../docs/phase2/gold/annotations-role.jsonl");
        }
        Map<String, List<JsonNode>> groups = new LinkedHashMap<>();
        for (String line : Files.readAllLines(path)) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode row = json.readTree(line);
            groups.computeIfAbsent(row.get("group").asText(), key -> new ArrayList<>()).add(row);
        }
        int roleTotal = 0;
        int roleHit = 0;
        int normTotal = 0;
        int normHit = 0;
        int factTotal = 0;
        int factHit = 0;
        int factPredicted = 0;
        int factMatched = 0;
        int evidence = 0;
        int evidenceOk = 0;
        List<String> misses = new ArrayList<>();
        for (List<JsonNode> rows : groups.values()) {
            List<DocumentNode> nodes = new ArrayList<>();
            for (JsonNode row : rows) {
                String text = row.get("text").asText();
                nodes.add(new DocumentNode(
                        row.get("policy_id").asLong(), 1L, row.get("group").asText(), "条",
                        row.get("node_key").asText(),
                        row.get("parent_key").isNull() ? null : row.get("parent_key").asText(),
                        row.get("node_type").asText(), 1, "", null, nodes.size() + 1,
                        0, text.length(), text, List.of()));
            }
            SemanticResult result = analyzer.analyze(nodes);
            Map<String, RoleAssignment> roles = new LinkedHashMap<>();
            for (RoleAssignment role : result.roles()) {
                roles.put(role.nodeKey(), role);
            }
            for (JsonNode row : rows) {
                String key = row.get("node_key").asText();
                RoleAssignment role = roles.get(key);
                roleTotal++;
                if (role != null && row.get("role").asText().equals(role.role())) {
                    roleHit++;
                } else {
                    misses.add(key + " role want " + row.get("role").asText()
                            + " got " + (role == null ? "null" : role.role() + " / " + role.reason()));
                }
                List<NormRecord> norms = result.norms().stream().filter(n -> key.equals(n.nodeKey())).toList();
                if (row.get("norm_expected").asBoolean()) {
                    normTotal++;
                    String snippet = row.get("evidence_contains").asText();
                    boolean covered = norms.stream().anyMatch(n -> n.evidenceText().contains(snippet));
                    if (row.has("also_contains")) {
                        String also = row.get("also_contains").asText();
                        covered = covered && norms.stream().anyMatch(n -> n.evidenceText().contains(also));
                    }
                    if (covered) {
                        normHit++;
                    } else {
                        misses.add(key + " norm missing " + snippet + " actual "
                                + norms.stream().map(NormRecord::evidenceText).toList());
                    }
                }
                if (row.has("fact_field")) {
                    factTotal++;
                }
                if (row.has("predicate_code")) {
                    String code = row.get("predicate_code").asText();
                    if (result.rules().stream().noneMatch(r -> key.equals(r.nodeKey())
                            && code.equals(r.predicateCode()))) {
                        misses.add(key + " predicate " + code);
                    }
                }
            }
            for (NormRecord norm : result.norms()) {
                evidence++;
                DocumentNode node = nodes.stream().filter(n -> n.nodeKey().equals(norm.nodeKey())).findFirst().orElseThrow();
                boolean inside = norm.evidenceCharStart() >= node.charStart()
                        && norm.evidenceCharEnd() <= node.charEnd()
                        && node.text().substring(norm.evidenceCharStart() - node.charStart(),
                        norm.evidenceCharEnd() - node.charStart()).equals(norm.evidenceText());
                if (inside) {
                    evidenceOk++;
                } else {
                    misses.add(norm.normKey() + " evidence outside node");
                }
            }
            for (RuleCandidate rule : result.rules()) {
                if (!RuleCandidate.FACT.equals(rule.kind())) {
                    continue;
                }
                factPredicted++;
                boolean matched = rows.stream().anyMatch(row -> rule.nodeKey().equals(row.get("node_key").asText())
                        && row.has("fact_field")
                        && rule.field().equals(row.get("fact_field").asText())
                        && rule.op().equals(row.get("fact_op").asText())
                        && rule.value().equals(row.get("fact_value").asText()));
                if (matched) {
                    factMatched++;
                } else {
                    misses.add(rule.nodeKey() + " extra fact " + rule.field() + " " + rule.op() + " " + rule.value());
                }
            }
            for (JsonNode row : rows) {
                if (!row.has("fact_field")) {
                    continue;
                }
                boolean matched = result.rules().stream().anyMatch(rule -> RuleCandidate.FACT.equals(rule.kind())
                        && rule.nodeKey().equals(row.get("node_key").asText())
                        && rule.field().equals(row.get("fact_field").asText())
                        && rule.op().equals(row.get("fact_op").asText())
                        && rule.value().equals(row.get("fact_value").asText()));
                if (matched) {
                    factHit++;
                } else {
                    misses.add(row.get("node_key").asText() + " fact not produced");
                }
            }
        }
        assertTrue(misses.isEmpty(), String.join("\n", misses));
        assertEquals(1.0, ratio(roleHit, roleTotal), 0.0001);
        assertEquals(1.0, ratio(normHit, normTotal), 0.0001);
        assertEquals(1.0, ratio(evidenceOk, evidence), 0.0001);
        assertEquals(1.0, ratio(factMatched, factPredicted), 0.0001);
        assertEquals(1.0, ratio(factHit, factTotal), 0.0001);
        assertTrue(roleTotal >= 15);
    }

    @Test
    void sameRankConflictStaysUndeterminedAndHigherRankKeepsBothSides() {
        NormRecord allow = norm(17L, LeaseSemanticAnalyzer.PERMISSION, "可以采用单一来源谈判方式", "a#1");
        NormRecord deny = norm(20L, LeaseSemanticAnalyzer.PROHIBITION, "不得直接采用单一来源谈判方式", "b#1");
        List<ConflictDetector.Conflict> higher = ConflictDetector.detect(List.of(allow, deny), Map.of(17L, 2, 20L, 3));
        assertEquals(1, higher.size());
        assertEquals(ConflictDetector.RESOLVED_HIGHER_AUTHORITY, higher.get(0).status());
        assertTrue(higher.get(0).normKeys().containsAll(List.of("a#1", "b#1")));
        List<ConflictDetector.Conflict> same = ConflictDetector.detect(List.of(allow, deny), Map.of(17L, 3, 20L, 3));
        assertEquals(ConflictDetector.UNDETERMINED, same.get(0).status());
        assertEquals(2, same.get(0).normKeys().size());
    }

    @Test
    void ruleVersionOverridesDraftOnlyWhenActive() {
        RuleVersion active = new RuleVersion();
        active.setStatus("active");
        active.setVersionNo(2);
        active.setDsl("[\"version\"]");
        active.setEffectiveFrom(LocalDateTime.of(2020, 1, 1, 0, 0));
        assertEquals("[\"version\"]", RuleVersionSelector.effectiveDsl(
                "[\"draft\"]", List.of(active), LocalDateTime.of(2026, 1, 1, 0, 0)));
        active.setStatus("superseded");
        assertEquals("[\"draft\"]", RuleVersionSelector.effectiveDsl(
                "[\"draft\"]", List.of(active), LocalDateTime.of(2026, 1, 1, 0, 0)));
        assertEquals("[\"draft\"]", RuleVersionSelector.effectiveDsl(
                "[\"draft\"]", List.of(), LocalDateTime.of(2026, 1, 1, 0, 0)));
    }

    @Test
    void projectionInactivatesMissingNodesAndNeverDeletes() {
        DocumentNode item = node(16, "16:c:i", null, DocumentNode.ITEM, "应当备案。");
        DocumentNode sentence = node(16, "16:c:s", null, DocumentNode.SENTENCE, "应当备案。");
        DocumentNode paragraph = node(16, "16:c:p", null, DocumentNode.PARAGRAPH, "应当备案。");
        List<ClauseProjectionPlanner.Op> ops = ClauseProjectionPlanner.plan(
                List.of(item, sentence, paragraph),
                Map.of("16:c:i", LeaseSemanticAnalyzer.OBLIGATION),
                Set.of("16:c:i", "16:old"));
        assertEquals(List.of("UPSERT", "UPSERT", "INACTIVATE"), ops.stream().map(op -> op.action().name()).toList());
        assertEquals("16:c:i", ops.get(0).nodeKey());
        assertEquals("16:c:p", ops.get(1).nodeKey());
        assertEquals("16:old", ops.get(2).nodeKey());
        assertFalse(ops.stream().anyMatch(op -> op.action().name().contains("DELETE")));

        DocumentNode onlyParagraph = node(16, "16:solo:p", null, DocumentNode.PARAGRAPH, "应当报告。");
        List<ClauseProjectionPlanner.Op> solo = ClauseProjectionPlanner.plan(
                List.of(onlyParagraph), Map.of(), Set.of());
        assertEquals(1, solo.size());
        assertEquals(ClauseProjectionPlanner.Action.UPSERT, solo.get(0).action());
    }

    @Test
    void headingKeepsSectionAndItemTitles() {
        DocumentNode section = node(18, "p", null, DocumentNode.PARAGRAPH, "总则");
        DocumentNode item = node(18, "i", null, DocumentNode.ITEM, "目的\n为规范公司物业租赁，保障双方权益。");
        assertEquals("总则", ChunkText.sectionTitle(List.of(section, item), item));
        assertEquals("一、总则 （一）目的", ChunkText.heading("一、", "总则", "（一）", item.text()));
        assertEquals("合法合规原则", ChunkText.itemTitle("合法合规原则。严格执行国家资产评估法律法规。"));
    }

    @Test
    void listItemWithoutParentInheritsIntroProhibition() {
        SemanticResult result = analyzer.analyze(List.of(
                node(16, "p", null, DocumentNode.PARAGRAPH, "单位政府物业有下列情形之一的，不得出租："),
                node(16, "seized", null, DocumentNode.ITEM, "已被依法查封；"),
                node(16, "coowner", null, DocumentNode.ITEM, "未依法取得相关产权共有人同意；")));
        assertEquals(LeaseSemanticAnalyzer.VIOLATION, result.roles().get(1).role());
        assertTrue(result.roles().get(1).inherited());
        assertTrue(result.rules().stream().anyMatch(rule -> "seized".equals(rule.nodeKey())
                && "property_status".equals(rule.field()) && "SEIZED".equals(rule.value())));
        RuleCandidate coowner = result.rules().stream().filter(rule -> "coowner".equals(rule.nodeKey())).findFirst().orElseThrow();
        assertEquals(2, coowner.terms().size());
        assertEquals("false", coowner.terms().get(1).value());
    }

    @Test
    void annualFilingMentionDoesNotBecomeAppraisalFilingRule() {
        SemanticResult result = analyzer.analyze(List.of(node(16, "n", null, DocumentNode.PARAGRAPH,
                "考核结果应按年度报主管部门、财政部门备案。")));
        assertTrue(result.rules().stream().noneMatch(rule -> "fiscal_filing_no".equals(rule.field())));
    }

    @Test
    void releaseChoosesTheActiveItemWithTheSameText() {
        ClauseItem seized = item(1L, "已被依法查封；");
        ClauseItem danger = item(2L, "经鉴定为危险建筑；");
        assertEquals(1L, LeaseRuleRelease.chooseItem("已被依法查封；", List.of(seized, danger)));
        assertNull(LeaseRuleRelease.chooseItem("一段对不上的旧条款全文", List.of(seized, danger)));
        assertEquals(2L, LeaseRuleRelease.chooseItem("对不上", List.of(danger)));
    }

    @Test
    void scopeDropsRulesFromOtherPoliciesAndKeepsUnscopedRules() {
        Rule municipal = new Rule();
        municipal.setClauseId(100L);
        Rule district = new Rule();
        district.setClauseId(200L);
        Rule loose = new Rule();
        List<Rule> kept = LeaseRuleScope.keep(List.of(municipal, district, loose),
                Map.of(100L, 16L, 200L, 17L), Set.of(16L));
        assertEquals(List.of(municipal, loose), kept);
    }

    private static double ratio(int hit, int total) {
        return total == 0 ? 0 : (double) hit / total;
    }

    private static ClauseItem item(long id, String text) {
        ClauseItem item = new ClauseItem();
        item.setId(id);
        item.setItemText(text);
        return item;
    }

    private static DocumentNode node(long policy, String key, String parent, String type, String text) {
        return new DocumentNode(policy, 1L, "c", "第一条", key, parent, type, 1, "", null, 1,
                0, text.length(), text, List.of());
    }

    private static NormRecord norm(long policy, String modality, String evidence, String normKey) {
        return new NormRecord(policy, 1L, normKey, normKey, 1, modality, "", "", "", "", "", "",
                evidence, 0, evidence.length());
    }
}
