package com.pcmvp.policy.structure.semantic;

import com.pcmvp.policy.structure.parser.DocumentNode;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** chunk 正文：本项原文，加上父项一句上文。不把同条其他项拼进来。 */
public final class ChunkText {

    private static final Pattern LEAD_TITLE = Pattern.compile("^([^。；;：:\\n]{2,16})[。.;；：:]");

    private ChunkText() {
    }

    public static String content(String clauseNo, String marker, String parentText, String text) {
        StringBuilder sb = new StringBuilder();
        if (clauseNo != null && !clauseNo.isBlank()) {
            sb.append(clauseNo.trim());
        }
        if (marker != null && !marker.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(marker.trim());
        }
        if (!sb.isEmpty()) {
            sb.append('\n');
        }
        if (parentText != null && !parentText.isBlank()) {
            String parent = parentText.replace('\n', ' ').replace('\r', ' ').trim();
            if (parent.length() > 80) {
                parent = parent.substring(0, 80);
            }
            sb.append("上文：").append(parent).append('\n');
        }
        sb.append(text == null ? "" : text.strip());
        return sb.toString();
    }

    /**
     * 页面标题：条号、章名、项号、项题。例如「一、总则 （一）目的」。
     * 不写角色码。
     */
    public static String heading(String clauseNo, String sectionTitle, String marker, String text) {
        StringBuilder sb = new StringBuilder();
        String no = clauseNo == null ? "" : clauseNo.trim();
        String section = sectionTitle == null ? "" : sectionTitle.trim();
        if (!no.isEmpty()) {
            sb.append(no);
            if (!section.isEmpty() && !no.contains(section)) {
                if (no.endsWith("、") || no.endsWith(".")) {
                    sb.append(section);
                } else {
                    sb.append(' ').append(section);
                }
            }
        } else if (!section.isEmpty()) {
            sb.append(section);
        }
        String mark = marker == null ? "" : marker.trim();
        String item = itemTitle(text);
        if (section.equals(item)) {
            item = "";
        }
        if (!mark.isEmpty()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(mark);
            if (!item.isEmpty()) {
                if (!mark.endsWith("）") && !mark.endsWith(")")) {
                    sb.append(' ');
                }
                sb.append(item);
            }
        } else if (!item.isEmpty()) {
            if (sb.isEmpty()) {
                sb.append(item);
            } else if (no.endsWith("、") || no.endsWith(".")) {
                sb.append(item);
            } else {
                sb.append(' ').append(item);
            }
        }
        String heading = sb.toString().trim();
        return heading.length() <= 255 ? heading : heading.substring(0, 255);
    }

    /** 同条里、本项之前最近的短标题段，如「总则」「工作原则」。 */
    public static String sectionTitle(List<DocumentNode> ordered, DocumentNode node) {
        if (ordered == null || node == null) {
            return "";
        }
        int idx = ordered.indexOf(node);
        if (idx < 0) {
            return "";
        }
        for (int i = idx - 1; i >= 0; i--) {
            DocumentNode prev = ordered.get(i);
            if (!sameClause(node, prev)) {
                return "";
            }
            if (!DocumentNode.PARAGRAPH.equals(prev.nodeType())) {
                continue;
            }
            return shortTitle(prev.text()) ? firstLine(prev.text()) : "";
        }
        return "";
    }

    /** 单独成行的短标题，或句号前的短题，如「目的」「合法合规原则」。 */
    public static String itemTitle(String text) {
        String line = firstLine(text);
        if (line.isEmpty()) {
            return "";
        }
        if (shortTitle(line) && !line.equals(text == null ? "" : text.strip())) {
            return line;
        }
        if (shortTitle(line) && !line.contains("。") && !line.contains("；")) {
            return line;
        }
        Matcher matcher = LEAD_TITLE.matcher(text == null ? "" : text.strip());
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return "";
    }

    private static boolean shortTitle(String text) {
        String line = firstLine(text);
        if (line.length() < 2 || line.length() > 16) {
            return false;
        }
        return line.indexOf('。') < 0 && line.indexOf('；') < 0 && line.indexOf(';') < 0 && line.indexOf('，') < 0;
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        String stripped = text.strip();
        int breakAt = stripped.indexOf('\n');
        if (breakAt < 0) {
            breakAt = stripped.indexOf('\r');
        }
        return (breakAt < 0 ? stripped : stripped.substring(0, breakAt)).trim();
    }

    private static boolean sameClause(DocumentNode left, DocumentNode right) {
        if (left.clauseId() != null && right.clauseId() != null) {
            return left.clauseId().equals(right.clauseId());
        }
        return left.clauseKey() != null && left.clauseKey().equals(right.clauseKey());
    }
}
