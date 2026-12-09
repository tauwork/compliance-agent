package com.pcmvp.policy.structure.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Phase 1 shadow 导出（一次性测试工具）。
 *
 * <p>默认跳过；用 -Dphase1.shadow.export=true 运行。
 * <p>输入：docs/phase1/shadow/input.tsv（policy_id, clause_id, clause_key, clause_no, content_base64）
 * <p>输出：docs/phase1/shadow/annotations-{policyId}-shadow.jsonl
 * <p>不写 clause_item，不写业务库。
 */
class ShadowExportTest {

    private final LeaseStructureParser parser = new LeaseStructureParser();
    private final ObjectMapper om = new ObjectMapper();

    @Test
    void exportShadowJsonl() throws IOException {
        Assumptions.assumeTrue(Boolean.getBoolean("phase1.shadow.export"),
                "set -Dphase1.shadow.export=true to run");

        Path root = Path.of(System.getProperty("phase1.shadow.root", "docs/phase1/shadow"));
        if (Files.notExists(root)) {
            root = Path.of("..", "docs", "phase1", "shadow");
        }
        Path input = root.resolve("input.tsv");
        assertFalse(Files.notExists(input), "missing input: " + input.toAbsolutePath());

        String profileCode = System.getProperty("phase1.shadow.profile", "").trim();
        ParserProfile profile = profileCode.isEmpty() ? null
                : new ParserProfileRegistry("classpath:parser-profiles.yml", "lease-default")
                .resolve(profileCode);
        if (profile != null) {
            root = root.resolve(profileCode);
        }
        Files.createDirectories(root);

        Map<Long, List<ClauseText>> byPolicy = new LinkedHashMap<>();
        for (String line : Files.readAllLines(input, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            String[] p = line.split("\t", -1);
            if (p.length < 5) continue;
            long policyId = Long.parseLong(p[0]);
            long clauseId = Long.parseLong(p[1]);
            String clauseKey = p[2];
            String clauseNo = p[3];
            String content = new String(Base64.getDecoder().decode(p[4]), StandardCharsets.UTF_8);
            byPolicy.computeIfAbsent(policyId, k -> new ArrayList<>())
                    .add(new ClauseText(policyId, clauseId, clauseKey, clauseNo, content));
        }

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("parser_version", LeaseStructureParser.PARSER_VERSION);
        manifest.put("profile", profile == null ? "lease-default" : profile.getCode());
        manifest.put("policies", new ArrayList<>());
        for (Map.Entry<Long, List<ClauseText>> e : byPolicy.entrySet()) {
            ShadowParseResult result = profile == null
                    ? parser.parsePolicy(e.getKey(), e.getValue())
                    : parser.parsePolicy(e.getKey(), e.getValue(), profile);
            Path out = root.resolve("annotations-" + e.getKey() + "-shadow.jsonl");
            try (var w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
                for (DocumentNode n : result.nodes()) {
                    w.write(om.writeValueAsString(n));
                    w.newLine();
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("policy_id", e.getKey());
            row.put("clauses", e.getValue().size());
            row.put("nodes", result.nodes().size());
            row.put("edges", result.diagnostics().edgeCount());
            row.put("fragments", result.diagnostics().fragmentNodes());
            row.put("numbering_errors", result.diagnostics().numberingErrors());
            row.put("file", out.getFileName().toString());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = (List<Map<String, Object>>) manifest.get("policies");
            rows.add(row);
        }
        Files.writeString(root.resolve("shadow-manifest.json"),
                om.writerWithDefaultPrettyPrinter().writeValueAsString(manifest),
                StandardCharsets.UTF_8);
    }
}
