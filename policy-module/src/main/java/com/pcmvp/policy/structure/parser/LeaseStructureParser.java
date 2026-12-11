package com.pcmvp.policy.structure.parser;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phase 1 租赁文档条内结构解析器（确定性，不调用 LLM）。
 *
 * <p>只处理 clause.content，不重新识别章/节/条；不产出 CHAPTER/SECTION/ARTICLE 节点。
 * <p>REFERENCE / PROVISO 只作为 document_edge，不参与切树。
 * <p>编号体例由 {@link ParserProfile} 提供；新增体例只改 YAML，不改本类。
 * <p>本类只返回 shadow 结果，不写 clause_item。
 */
@Component
public class LeaseStructureParser {

    public static final String PARSER_VERSION = "lease-structure-2";

    private final ParserProfile defaultProfile;

    public LeaseStructureParser() {
        this(ParserProfile.leaseDefault());
    }

    public LeaseStructureParser(ParserProfile defaultProfile) {
        this.defaultProfile = defaultProfile;
    }

    public ShadowParseResult parsePolicy(Long policyId, List<ClauseText> clauses) {
        return parsePolicy(policyId, clauses, defaultProfile);
    }

    public ShadowParseResult parsePolicy(Long policyId, List<ClauseText> clauses, ParserProfile profile) {
        CompiledProfile compiled = profile.compiled();
        List<DocumentNode> all = new ArrayList<>();
        int edges = 0;
        int fragments = 0;
        int numberingErrors = 0;
        for (ClauseText clause : clauses) {
            List<DocumentNode> nodes = parse(clause, compiled);
            all.addAll(nodes);
            for (DocumentNode n : nodes) {
                edges += n.edges() == null ? 0 : n.edges().size();
                if (isFragment(n.text())) {
                    fragments++;
                }
                if (n.marker() != null && !n.marker().isBlank()
                        && (n.markerSeq() == null || n.markerSeq() <= 0)) {
                    numberingErrors++;
                }
            }
        }
        return new ShadowParseResult(policyId, all,
                new ParserDiagnostics(clauses.size(), all.size(), edges, 0, fragments,
                        numberingErrors, PARSER_VERSION, compiled.code()));
    }

    public List<DocumentNode> parse(ClauseText clause) {
        return parse(clause, defaultProfile);
    }

    public List<DocumentNode> parse(ClauseText clause, ParserProfile profile) {
        return parse(clause, profile.compiled());
    }

    private List<DocumentNode> parse(ClauseText clause, CompiledProfile profile) {
        String content = normalize(clause.content());
        String clauseKey = clause.clauseKey() == null || clause.clauseKey().isBlank()
                ? clause.policyId() + ":" + clause.clauseNo()
                        + (clause.clauseId() == null ? "" : ":" + clause.clauseId())
                : clause.clauseKey();

        List<NodeDraft> drafts = new ArrayList<>();
        NodeDraft current = null;
        int rootSeq = 0;
        int globalSeq = 0;
        Map<String, Integer> subSeq = new LinkedHashMap<>();

        int offset = 0;
        while (offset <= content.length()) {
            int nl = content.indexOf('\n', offset);
            int lineEnd = nl < 0 ? content.length() : nl;
            int lineEndExclusive = nl < 0 ? content.length() : nl + 1;
            String line = content.substring(offset, lineEnd);

            if (line.isBlank()) {
                current = finish(content, current, drafts);
                if (nl < 0) break;
                offset = lineEndExclusive;
                continue;
            }

            LineMatch item = match(profile.itemRules(), line);
            if (item != null) {
                String marker = marker(item, profile);
                int bodyStart = offset + item.matcher().end();
                current = finish(content, current, drafts);
                rootSeq++;
                globalSeq++;
                current = newNode(clause, clauseKey, DocumentNode.ITEM, bodyStart,
                        lineEndExclusive, marker, seq(item), globalSeq,
                        "i" + rootSeq, null, null);
                if (nl < 0) break;
                offset = lineEndExclusive;
                continue;
            }

            LineMatch sub = match(profile.subItemRules(), line);
            if (sub != null) {
                String marker = marker(sub, profile);
                int bodyStart = offset + sub.matcher().end();
                String parentKey = null;
                String parentPath = null;
                if (current != null) {
                    if (DocumentNode.ITEM.equals(current.nodeType)) {
                        parentKey = current.nodeKey;
                        parentPath = current.path;
                    } else if (DocumentNode.SUBITEM.equals(current.nodeType) && current.parentKey != null) {
                        parentKey = current.parentKey;
                        parentPath = current.parentPath;
                    }
                }
                current = finish(content, current, drafts);
                globalSeq++;
                if (parentKey != null) {
                    int n = subSeq.merge(parentKey, 1, Integer::sum);
                    current = newNode(clause, clauseKey, DocumentNode.SUBITEM, bodyStart,
                            lineEndExclusive, marker, seq(sub), globalSeq,
                            parentPath + "-" + n, parentKey, parentPath);
                } else {
                    rootSeq++;
                    current = newNode(clause, clauseKey, DocumentNode.ITEM, bodyStart,
                            lineEndExclusive, marker, seq(sub), globalSeq,
                            "i" + rootSeq, null, null);
                }
                if (nl < 0) break;
                offset = lineEndExclusive;
                continue;
            }

            if (current == null) {
                rootSeq++;
                globalSeq++;
                current = newNode(clause, clauseKey, DocumentNode.PARAGRAPH, offset,
                        lineEndExclusive, "", null, globalSeq, "p" + rootSeq, null, null);
            } else {
                String prev = content.substring(current.start, current.end).stripTrailing();
                if (!prev.isEmpty() && profile.sentenceEndChars().contains(prev.charAt(prev.length() - 1))) {
                    current = finish(content, current, drafts);
                    rootSeq++;
                    globalSeq++;
                    current = newNode(clause, clauseKey, DocumentNode.PARAGRAPH, offset,
                            lineEndExclusive, "", null, globalSeq, "p" + rootSeq, null, null);
                } else {
                    current.end = lineEndExclusive;
                }
            }
            if (nl < 0) break;
            offset = lineEndExclusive;
        }
        current = finish(content, current, drafts);

        // 引用/但书边：只记边，不生成节点。
        Map<String, String> markerToKey = new LinkedHashMap<>();
        for (NodeDraft d : drafts) {
            if ((DocumentNode.ITEM.equals(d.nodeType) || DocumentNode.SUBITEM.equals(d.nodeType))
                    && d.marker != null && !d.marker.isBlank()) {
                markerToKey.put(d.marker, d.nodeKey);
            }
        }
        List<DocumentNode> out = new ArrayList<>();
        for (NodeDraft d : drafts) {
            List<DocumentEdge> edges = buildEdges(d, markerToKey, profile);
            out.add(new DocumentNode(d.policyId, d.clauseId, d.clauseKey, d.clauseNo,
                    d.nodeKey, d.parentKey, d.nodeType, d.level, d.marker, d.markerSeq,
                    d.seq, d.start, d.end, d.text, edges));
        }
        return out;
    }

    private static LineMatch match(List<CompiledMarkerRule> rules, String line) {
        for (CompiledMarkerRule rule : rules) {
            Matcher matcher = rule.pattern().matcher(line);
            if (matcher.find()) {
                return new LineMatch(rule, matcher);
            }
        }
        return null;
    }

    private static String marker(LineMatch match, CompiledProfile profile) {
        if ("arabic".equals(match.rule().markerStyle())) {
            return seq(match) + ".";
        }
        return match.matcher().group(1);
    }

    private static int seq(LineMatch match) {
        String group = match.rule().numGroup();
        String token;
        try {
            token = match.matcher().group(group);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("parser profile " + match.rule().type()
                    + " regex has no group '" + group + "': " + match.rule().pattern().pattern(), e);
        }
        return parseSeq(token);
    }

    static int parseSeq(String token) {
        if (token == null || token.isBlank()) {
            return 0;
        }
        String s = token.strip();
        if (s.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(s);
        }
        char c = s.charAt(0);
        if (c >= '①' && c <= '⑳') {
            return c - '①' + 1;
        }
        return cnToInt(s);
    }

    private List<DocumentEdge> buildEdges(NodeDraft d, Map<String, String> markerToKey,
                                          CompiledProfile profile) {
        List<DocumentEdge> edges = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String text = d.text;

        for (ItemRef ref : iterItemRefs(text, profile.itemReferencePatterns())) {
            String target = markerToKey.get(ref.marker());
            addEdge(edges, seen, DocumentEdge.REFERENCE, ref.marker(), ref.start(), ref.end(),
                    target, target == null ? DocumentEdge.UNRESOLVED : DocumentEdge.RESOLVED);
        }
        for (Pattern pattern : profile.articleReferencePatterns()) {
            Matcher article = pattern.matcher(text);
            while (article.find()) {
                addEdge(edges, seen, DocumentEdge.REFERENCE, article.group(), article.start(), article.end(),
                        null, DocumentEdge.UNRESOLVED);
            }
        }
        for (Pattern pattern : profile.provisoPatterns()) {
            Matcher proviso = pattern.matcher(text);
            while (proviso.find()) {
                addEdge(edges, seen, DocumentEdge.PROVISO, proviso.group(), proviso.start(), proviso.end(),
                        d.parentKey == null ? d.nodeKey : d.parentKey, DocumentEdge.RESOLVED);
            }
        }
        return edges;
    }

    private static void addEdge(List<DocumentEdge> edges, Set<String> seen, String type,
                                String targetText, int start, int end, String toNodeKey, String status) {
        String key = type + "|" + start + "|" + end + "|" + toNodeKey + "|" + status;
        if (!seen.add(key)) return;
        edges.add(new DocumentEdge(type, targetText, start, end, toNodeKey, status));
    }

    private record LineMatch(CompiledMarkerRule rule, Matcher matcher) {
    }

    private record ItemRef(String marker, int start, int end) {
    }

    private static List<ItemRef> iterItemRefs(String text, List<Pattern> patterns) {
        List<ItemRef> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Pattern pattern : patterns) {
            Matcher m = pattern.matcher(text);
            while (m.find()) {
                int j = m.end();
                j = skipWhitespace(text, j);
                // 跳过连续的引用标记，例如（二）（三）项
                boolean advanced = true;
                while (advanced) {
                    advanced = false;
                    for (Pattern next : patterns) {
                        Matcher m2 = next.matcher(text);
                        m2.region(j, text.length());
                        if (m2.lookingAt()) {
                            j = skipWhitespace(text, m2.end());
                            advanced = true;
                            break;
                        }
                    }
                }
                if (j < text.length() && text.charAt(j) == '项') {
                    String key = m.start() + "|" + m.end();
                    if (seen.add(key)) {
                        out.add(new ItemRef(m.group(1), m.start(), m.end()));
                    }
                }
            }
        }
        return out;
    }

    private static int skipWhitespace(String text, int index) {
        int j = index;
        while (j < text.length() && Character.isWhitespace(text.charAt(j))) j++;
        return j;
    }

    private static NodeDraft finish(String content, NodeDraft current, List<NodeDraft> drafts) {
        if (current == null) return null;
        int start = current.start;
        int end = current.end;
        while (start < end && Character.isWhitespace(content.charAt(start))) start++;
        while (end > start && Character.isWhitespace(content.charAt(end - 1))) end--;
        if (end > start) {
            current.start = start;
            current.end = end;
            current.text = content.substring(start, end);
            drafts.add(current);
        }
        return null;
    }

    private static NodeDraft newNode(ClauseText clause, String clauseKey, String nodeType,
                                     int start, int end, String marker, Integer markerSeq, int seq,
                                     String path, String parentKey, String parentPath) {
        NodeDraft d = new NodeDraft();
        d.policyId = clause.policyId();
        d.clauseId = clause.clauseId();
        d.clauseKey = clauseKey;
        d.clauseNo = clause.clauseNo();
        d.nodeKey = clauseKey + "/" + path;
        d.parentKey = parentKey;
        d.nodeType = nodeType;
        d.level = parentKey == null ? 1 : 2;
        d.marker = marker;
        d.markerSeq = markerSeq;
        d.seq = seq;
        d.start = start;
        d.end = end;
        d.path = path;
        d.parentPath = parentPath;
        return d;
    }

    private static String normalize(String s) {
        return s == null ? "" : s.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static boolean isFragment(String text) {
        String t = text == null ? "" : text.strip();
        if (t.isEmpty()) return false;
        if (t.length() <= 2) return true;
        return t.equals("项、第")
                || t.equals("项的情形处理；")
                || t.equals("项的情形处理;")
                || t.startsWith("项方式")
                || t.startsWith("项可以");
    }

    private static int cnToInt(String s) {
        if (s == null || s.isBlank()) return 0;
        if (s.chars().allMatch(Character::isDigit)) return Integer.parseInt(s);
        return switch (s) {
            case "零" -> 0;
            case "一" -> 1;
            case "二" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            case "九" -> 9;
            case "十" -> 10;
            default -> {
                if (s.contains("十")) {
                    String[] parts = s.split("十", -1);
                    int tens = parts[0].isEmpty() ? 1 : cnToInt(parts[0]);
                    int ones = parts.length > 1 && !parts[1].isEmpty() ? cnToInt(parts[1]) : 0;
                    yield tens * 10 + ones;
                }
                yield 0;
            }
        };
    }

    private static final class NodeDraft {
        Long policyId;
        Long clauseId;
        String clauseKey;
        String clauseNo;
        String nodeKey;
        String parentKey;
        String nodeType;
        int level;
        String marker;
        Integer markerSeq;
        int seq;
        int start;
        int end;
        String text;
        String path;
        String parentPath;
    }
}
