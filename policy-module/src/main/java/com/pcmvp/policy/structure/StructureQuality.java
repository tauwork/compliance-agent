package com.pcmvp.policy.structure;

import com.pcmvp.policy.ingest.ClauseDiagnostics;
import com.pcmvp.policy.structure.model.ClauseUnit;
import com.pcmvp.policy.structure.model.StructuredDocument;

/**
 * 结构质量诊断：按结构模式比较“正文编号数量”和“实际切出的 clause 数量”。
 * <p>不再用“第X条命中率”单独判断 ITEM 文档，避免把正常的「一、二、三、」误报成编号异常。
 */
public final class StructureQuality {

    private StructureQuality() {
    }

    public static String warning(StructuredDocument doc, String text) {
        if (doc == null || text == null || text.isBlank()) {
            return null;
        }
        String mode = doc.structureMode() == null ? "PARAGRAPH" : doc.structureMode();
        int headings;
        if ("ARTICLE".equals(mode)) {
            headings = ClauseDiagnostics.articleHeadingCount(text);
        } else if ("ITEM".equals(mode)) {
            headings = ClauseDiagnostics.itemHeadingCount(text);
        } else {
            headings = Math.max(ClauseDiagnostics.articleHeadingCount(text),
                    ClauseDiagnostics.itemHeadingCount(text));
        }
        int clauses = doc.clauses().size();
        if (headings >= 5 && clauses < (int) Math.ceil(headings * 0.8)) {
            return "检测到 " + headings + " 个编号，但只识别出 " + clauses
                    + " 条（结构 " + mode + "），可能存在编号体例或字体映射问题，请人工校对";
        }
        if (headings >= 5 && !doc.clauses().isEmpty()) {
            ClauseUnit largest = null;
            for (ClauseUnit c : doc.clauses()) {
                if (largest == null || c.content().length() > largest.content().length()) {
                    largest = c;
                }
            }
            if (largest != null && largest.content().length() > text.length() / 2) {
                return "条款 " + largest.clauseNo() + " 占全文 " + largest.content().length()
                        + " 字，疑似把后续条款并入了当前条款，请人工校对";
            }
        }
        return null;
    }
}
