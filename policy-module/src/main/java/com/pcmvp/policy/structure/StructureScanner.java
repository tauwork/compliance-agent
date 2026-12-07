package com.pcmvp.policy.structure;

import com.pcmvp.policy.ingest.BlockCodec;
import com.pcmvp.policy.ingest.ClauseDiagnostics;
import com.pcmvp.policy.ingest.TextNormalizer;
import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.DocLocator;
import com.pcmvp.policy.structure.model.ChunkUnit;
import com.pcmvp.policy.structure.model.ClauseUnit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结构扫描器：把 blocks 切成条款（ClauseUnit）与分片（ChunkUnit）。
 * <p>纯解析，不依赖 Spring、不写库；预览与正式重建共用同一个实例逻辑。
 * <p>边界约定：
 * <ul>
 *   <li>条款正文不包含条号本身，从条号/标题之后开始；</li>
 *   <li>章节标题先关闭当前条款，再作为独立节点，避免“第二章”粘在上一条末尾；</li>
 *   <li>表格不混进条款正文，作为独立 table 块，有当前条款时挂到该条款；</li>
 *   <li>clause.content 始终是 sourceText 的连续子串（charStart/charEnd 可回查）。</li>
 * </ul>
 */
final class StructureScanner {

    private static final int TITLE_MAX = 30;

    private final String sourceText;
    private final List<DocBlock> blocks;
    private final int maxChunkChars;
    private final long policyId;
    private final BlockCodec codec;
    private final List<String> warnings = new ArrayList<>();

    StructureScanner(String sourceText, List<DocBlock> blocks, int maxChunkChars,
                     long policyId, BlockCodec codec) {
        // 兼容字符归一化放在扫描器入口，保证 rebuild/预览即使拿到的是历史脏文本也能正确识别；
        // 替换严格一对一，blocks 的 charStart/charEnd 仍然可用。
        this.sourceText = TextNormalizer.normalize(sourceText == null ? "" : sourceText);
        this.blocks = normalizeBlocks(blocks);
        this.maxChunkChars = maxChunkChars;
        this.policyId = policyId;
        this.codec = codec;
    }

    ScanResult scan() {
        List<Slice> lines = mergeBrokenArticles(flatten(blocks));
        if (lines.isEmpty() || sourceText.isBlank()) {
            warnings.add("empty document");
        }
        String mode = detectMode(lines);
        Pattern itemStart = itemStartPattern(mode, lines);
        List<Node> nodes = scanNodes(lines, mode, itemStart);
        List<ClauseUnit> clauses = new ArrayList<>();
        List<ChunkUnit> chunks = toChunks(nodes, clauses);
        if (clauses.isEmpty()) {
            warnings.add("structureMode=" + mode + ", no clause recognized");
        }
        addCoverageWarnings(mode, clauses);
        return new ScanResult(mode, clauses, chunks, warnings);
    }

    /**
     * 结构覆盖率诊断：不只看“有没有 clause”，还要看“正文里有多少条、切出来多少条”。
     * <p>老版本在康熙部首/Unicode 空格场景下会切出 6 条而不是 65 条，单看 warnings 里的
     * no clause recognized 不足以覆盖这种“切了一部分”的情况。
     */
    private void addCoverageWarnings(String mode, List<ClauseUnit> clauses) {
        int headings = ClauseDiagnostics.articleHeadingCount(sourceText);
        if (headings < 5) {
            return;
        }
        if (clauses.size() < (int) Math.ceil(headings * 0.8)) {
            warnings.add("article headings=" + headings + ", clauses=" + clauses.size()
                    + " (coverage too low, mode=" + mode + ")");
        }
        ClauseUnit largest = null;
        for (ClauseUnit c : clauses) {
            if (largest == null || c.content().length() > largest.content().length()) {
                largest = c;
            }
        }
        if (largest != null && sourceText.length() > 0
                && largest.content().length() > sourceText.length() / 2) {
            warnings.add("largest clause " + largest.content().length() + " chars: " + largest.clauseNo());
        }
    }

    private static List<DocBlock> normalizeBlocks(List<DocBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        List<DocBlock> out = new ArrayList<>(blocks.size());
        for (DocBlock b : blocks) {
            if (b == null) {
                out.add(null);
                continue;
            }
            String text = TextNormalizer.normalize(b.text());
            if (text == null || text.equals(b.text())) {
                out.add(b);
            } else {
                out.add(new DocBlock(text, b.kind(), b.page(), b.line(), b.style(),
                        b.confidence(), b.charStart(), b.charEnd()));
            }
        }
        return out;
    }

    // ---------------- 输入扁平化 ----------------

    private List<Slice> flatten(List<DocBlock> blocks) {
        List<Slice> out = new ArrayList<>();
        int runningLine = 0;
        for (DocBlock b : blocks) {
            if (b == null || DocBlock.KIND_PAGE_BREAK.equals(b.kind())) {
                continue;
            }
            if (DocBlock.KIND_TABLE.equals(b.kind())) {
                out.add(new Slice(b.text() == null ? "" : b.text(), b.charStart(), -1, 0,
                        b.page(), b.line(), true));
                continue;
            }
            String text = b.text() == null ? "" : b.text();
            int localStart = 0;
            int localIdx = 0;
            while (localStart <= text.length()) {
                int nl = text.indexOf('\n', localStart);
                int localEnd = nl < 0 ? text.length() : nl;
                String line = text.substring(localStart, localEnd);
                Integer lineNo = b.line() == null ? ++runningLine : b.line() + localIdx;
                if (b.line() != null) {
                    runningLine = Math.max(runningLine, lineNo);
                }
                out.add(new Slice(line, b.charStart() + localStart, -1, 0,
                        b.page(), lineNo, false));
                if (nl < 0) {
                    break;
                }
                localStart = nl + 1;
                localIdx++;
            }
        }
        return out;
    }

    /** PDF 抽出的“第五” + “条…”：合并成一行再扫描，偏移用 joinAt 映射回原文。 */
    private List<Slice> mergeBrokenArticles(List<Slice> lines) {
        List<Slice> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Slice cur = lines.get(i);
            if (!cur.table && cur.joinAt < 0 && i + 1 < lines.size()) {
                Slice next = lines.get(i + 1);
                if (!next.table
                        && StructurePatterns.BROKEN_ARTICLE_TAIL.matcher(cur.text).find()
                        && StructurePatterns.BROKEN_ARTICLE_HEAD.matcher(next.text).find()) {
                    cur = new Slice(cur.text + next.text, cur.start, cur.text.length(),
                            next.start, cur.page, cur.line, false);
                    i++;
                }
            }
            out.add(cur);
        }
        return out;
    }

    // ---------------- 编号体系识别 ----------------

    private String detectMode(List<Slice> lines) {
        int articleHits = 0;
        int itemHits = 0;
        int numberHits = 0;
        for (Slice s : lines) {
            if (s.table || s.text.isBlank() || StructurePatterns.isToc(s.text)) {
                continue;
            }
            if (StructurePatterns.ARTICLE.matcher(s.text).find()) {
                articleHits++;
            } else if (StructurePatterns.ITEM_CN.matcher(s.text).matches()
                    || StructurePatterns.ITEM_PAREN.matcher(s.text).matches()) {
                itemHits++;
            } else if (StructurePatterns.ITEM_NUM.matcher(s.text).matches()) {
                numberHits++;
            }
        }
        if (articleHits >= 2) {
            return "ARTICLE";
        }
        if (itemHits >= 2) {
            return "ITEM";
        }
        if (numberHits >= 2) {
            return "ITEM";
        }
        if (articleHits == 1) {
            return "ARTICLE";
        }
        return "PARAGRAPH";
    }

    /** ITEM 模式下作为条款起点的顶层编号：优先“一、”，其次“（一）”，最后数字项。 */
    private Pattern itemStartPattern(String mode, List<Slice> lines) {
        if (!"ITEM".equals(mode)) {
            return null;
        }
        int cn = 0;
        int paren = 0;
        int numTop = 0;
        int numAny = 0;
        for (Slice s : lines) {
            if (s.table || s.text.isBlank()) {
                continue;
            }
            if (StructurePatterns.ITEM_CN.matcher(s.text).matches()) {
                cn++;
            } else if (StructurePatterns.ITEM_PAREN.matcher(s.text).matches()) {
                paren++;
            }
            if (StructurePatterns.ITEM_NUM_TOP.matcher(s.text).matches()) {
                numTop++;
            }
            if (StructurePatterns.ITEM_NUM.matcher(s.text).matches()) {
                numAny++;
            }
        }
        if (cn >= 2) {
            return StructurePatterns.ITEM_CN;
        }
        if (paren >= 2) {
            return StructurePatterns.ITEM_PAREN;
        }
        if (numTop >= 2) {
            return StructurePatterns.ITEM_NUM_TOP;
        }
        if (numAny >= 2) {
            return StructurePatterns.ITEM_NUM;
        }
        return StructurePatterns.ITEM_CN;
    }

    // ---------------- 扫描 ----------------

    private List<Node> scanNodes(List<Slice> lines, String mode, Pattern itemStart) {
        List<Node> nodes = new ArrayList<>();
        Deque<Heading> stack = new ArrayDeque<>();
        Map<String, Integer> occurrences = new LinkedHashMap<>();
        ClauseBuilder current = null;
        SpanBuilder preamble = null;
        SpanBuilder paragraph = null;
        boolean seenClause = false;

        for (Slice s : lines) {
            if (s.table) {
                String owner = current == null ? null : current.clauseKey;
                closeClause(current, nodes);
                current = null;
                closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
                paragraph = null;
                closeSpan(preamble, NodeType.PREAMBLE, nodes);
                preamble = null;
                addTable(nodes, s, owner, pathOf(stack));
                continue;
            }
            if (s.text.isBlank()) {
                if (current != null) {
                    current.extend(s);
                } else {
                    closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
                    paragraph = null;
                }
                continue;
            }
            if (StructurePatterns.isToc(s.text)) {
                continue;
            }
            if (StructurePatterns.isAppendix(s.text)) {
                closeClause(current, nodes);
                current = null;
                closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
                paragraph = null;
                closeSpan(preamble, NodeType.PREAMBLE, nodes);
                preamble = null;
                addHeading(nodes, stack, NodeType.APPENDIX, s);
                continue;
            }
            if (StructurePatterns.isChapter(s.text)) {
                closeClause(current, nodes);
                current = null;
                closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
                paragraph = null;
                closeSpan(preamble, NodeType.PREAMBLE, nodes);
                preamble = null;
                addHeading(nodes, stack, NodeType.CHAPTER, s);
                continue;
            }
            if (StructurePatterns.isSection(s.text)) {
                closeClause(current, nodes);
                current = null;
                closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
                paragraph = null;
                closeSpan(preamble, NodeType.PREAMBLE, nodes);
                preamble = null;
                addHeading(nodes, stack, NodeType.SECTION, s);
                continue;
            }

            Matcher article = "ARTICLE".equals(mode) ? StructurePatterns.ARTICLE.matcher(s.text) : null;
            Matcher item = itemStart == null ? null : itemStart.matcher(s.text);
            if (article != null && article.find()) {
                closeClause(current, nodes);
                closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
                paragraph = null;
                closeSpan(preamble, NodeType.PREAMBLE, nodes);
                preamble = null;
                String clauseNo = article.group(1).trim();
                String rawTitle = article.group(2);
                // “第五条（一）……”里的（一）是子项编号，不是条标题：保留在正文里
                boolean titleLike = rawTitle != null && !rawTitle.isBlank()
                        && !rawTitle.trim().matches("[一二三四五六七八九十百零〇\\d\\s]+");
                String title = titleLike ? rawTitle : null;
                int contentIdx = titleLike ? article.end() : article.end(1);
                current = new ClauseBuilder(clauseNo, title, s, s.offsetOf(contentIdx),
                        pathOf(stack), nextKey(occurrences, clauseNo));
                seenClause = true;
                continue;
            }
            if (item != null && item.find()) {
                closeClause(current, nodes);
                closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
                paragraph = null;
                closeSpan(preamble, NodeType.PREAMBLE, nodes);
                preamble = null;
                int contentIdx = item.start(2);
                String clauseNo = s.text.substring(0, contentIdx).trim();
                current = new ClauseBuilder(clauseNo, null, s, s.offsetOf(contentIdx),
                        pathOf(stack), nextKey(occurrences, clauseNo));
                seenClause = true;
                continue;
            }

            if (current != null) {
                current.extend(s);
            } else if ("PARAGRAPH".equals(mode) || seenClause) {
                if (paragraph == null) {
                    paragraph = new SpanBuilder(s, pathOf(stack));
                } else {
                    paragraph.extend(s);
                }
            } else {
                if (preamble == null) {
                    preamble = new SpanBuilder(s, pathOf(stack));
                } else {
                    preamble.extend(s);
                }
            }
        }

        closeClause(current, nodes);
        closeSpan(paragraph, NodeType.PARAGRAPH, nodes);
        closeSpan(preamble, NodeType.PREAMBLE, nodes);
        return nodes;
    }

    private String nextKey(Map<String, Integer> occurrences, String clauseNo) {
        String normalized = normalizeNo(clauseNo);
        int n = occurrences.merge(normalized, 1, Integer::sum);
        return policyId + ":" + normalized + ":" + n;
    }

    /**
     * 条号归一化：去空格、全角数字转半角，并把“第八条”转成“第8条”。
     * <p>历史种子数据的 clause_no 是阿拉伯数字（第8条），原文多是中文数字（第八条），
     * 不统一就匹配不上，回填会把旧条款整批标 obsolete，规则/义务的 clause_id 也跟着悬空。
     */
    static String normalizeNo(String clauseNo) {
        if (clauseNo == null) {
            return "";
        }
        StringBuilder buf = new StringBuilder(clauseNo.length());
        for (int i = 0; i < clauseNo.length(); i++) {
            char c = clauseNo.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            if (c >= '０' && c <= '９') {
                c = (char) ('0' + (c - '０'));
            }
            buf.append(c);
        }
        return ARABIC_ARTICLE.matcher(buf.toString()).replaceAll(m ->
                "第" + chineseToArabic(m.group(1)) + "条");
    }

    private static final Pattern ARABIC_ARTICLE =
            Pattern.compile("第([一二三四五六七八九十百零〇两]+)条");

    /** 一百二十三 → 123；十一 → 11；二十 → 20。条号范围有限，支持到百位足够。 */
    static int chineseToArabic(String cn) {
        int total = 0;
        int current = 0;
        for (int i = 0; i < cn.length(); i++) {
            char c = cn.charAt(i);
            int digit = switch (c) {
                case '一' -> 1;
                case '二', '两' -> 2;
                case '三' -> 3;
                case '四' -> 4;
                case '五' -> 5;
                case '六' -> 6;
                case '七' -> 7;
                case '八' -> 8;
                case '九' -> 9;
                default -> 0;
            };
            if (digit > 0) {
                current = digit;
            } else if (c == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (c == '百') {
                total += (current == 0 ? 1 : current) * 100;
                current = 0;
            } else {
                // 零/〇：仅占位，下一位重新计数
                current = 0;
            }
        }
        return total + current;
    }

    private void addHeading(List<Node> nodes, Deque<Heading> stack, NodeType type, Slice s) {
        String raw = s.text;
        int lead = 0;
        while (lead < raw.length() && Character.isWhitespace(raw.charAt(lead))) {
            lead++;
        }
        int trail = raw.length();
        while (trail > lead && Character.isWhitespace(raw.charAt(trail - 1))) {
            trail--;
        }
        String text = raw.substring(lead, trail);
        if (type == NodeType.APPENDIX) {
            stack.clear();
            stack.addLast(new Heading(type, text));
        } else if (type == NodeType.CHAPTER) {
            // 新章开始：旧的章/节全部出栈，路径只保留当前章，避免“第一章 > 第二章”
            stack.clear();
            stack.addLast(new Heading(type, text));
        } else {
            while (!stack.isEmpty() && stack.peekLast().type == NodeType.SECTION) {
                stack.removeLast();
            }
            stack.addLast(new Heading(type, text));
        }
        Node n = new Node(type);
        n.text = text;
        n.start = s.offsetOf(lead);
        n.end = s.offsetOf(trail);
        n.page = s.page;
        n.line = s.line;
        n.path = pathOf(stack);
        nodes.add(n);
    }

    private void addTable(List<Node> nodes, Slice s, String ownerClauseKey, String path) {
        Node last = nodes.isEmpty() ? null : nodes.get(nodes.size() - 1);
        boolean adjacentTable = last != null && last.type == NodeType.TABLE && last.end + 1 == s.start;
        // docx 表格是一行一个 block：连续行继承首行归属并合并成一个 table 片，便于一次检索命中整张表
        String owner = ownerClauseKey != null ? ownerClauseKey
                : (adjacentTable ? last.ownerClauseKey : null);
        if (adjacentTable && java.util.Objects.equals(last.ownerClauseKey, owner)) {
            last.text = last.text + "\n" + s.text;
            last.end = s.endOffset();
            return;
        }
        Node n = new Node(NodeType.TABLE);
        n.text = s.text;
        n.start = s.start;
        n.end = s.endOffset();
        n.page = s.page;
        n.line = s.line;
        n.path = path;
        n.ownerClauseKey = owner;
        nodes.add(n);
    }

    private String pathOf(Deque<Heading> stack) {
        if (stack.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (Heading h : stack) {
            parts.add(h.text);
        }
        return String.join(" > ", parts);
    }

    private void closeClause(ClauseBuilder b, List<Node> nodes) {
        if (b == null) {
            return;
        }
        int start = b.contentStart;
        int end = b.contentEnd;
        while (start < end && Character.isWhitespace(sourceText.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(sourceText.charAt(end - 1))) {
            end--;
        }
        String content = end > start ? sourceText.substring(start, end) : "";
        Node n = new Node(NodeType.CLAUSE);
        n.key = b.clauseKey;
        n.clauseNo = b.clauseNo;
        n.title = firstNonBlank(b.title, deriveTitle(content));
        n.start = start;
        n.end = end;
        n.page = b.page;
        n.line = b.line;
        n.path = b.path;
        n.text = content;
        if (content.isEmpty()) {
            warnings.add("empty clause: " + b.clauseNo);
        }
        nodes.add(n);
    }

    private void closeSpan(SpanBuilder b, NodeType type, List<Node> nodes) {
        if (b == null) {
            return;
        }
        int start = b.start;
        int end = b.end;
        while (start < end && Character.isWhitespace(sourceText.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(sourceText.charAt(end - 1))) {
            end--;
        }
        if (end <= start) {
            return;
        }
        Node n = new Node(type);
        n.start = start;
        n.end = end;
        n.text = sourceText.substring(start, end);
        n.page = b.page;
        n.line = b.line;
        n.path = b.path;
        nodes.add(n);
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a.trim() : b;
    }

    private static String deriveTitle(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String first = content.lines().findFirst().orElse("").trim();
        int cut = first.indexOf('。');
        if (cut > 0) {
            first = first.substring(0, cut);
        }
        if (first.isBlank()) {
            return null;
        }
        return first.length() > TITLE_MAX ? first.substring(0, TITLE_MAX) : first;
    }

    // ---------------- 输出 ----------------

    private List<ChunkUnit> toChunks(List<Node> nodes, List<ClauseUnit> clauses) {
        List<ChunkUnit> chunks = new ArrayList<>();
        int order = 0;
        for (Node n : nodes) {
            if (n.type == NodeType.CLAUSE) {
                ClauseUnit cu = new ClauseUnit(
                        n.key, n.clauseNo, n.title, n.text, n.path, clauses.size() + 1,
                        n.start, n.end, n.page, n.line, locator(n.start, n.end), Hashes.sha256(n.text));
                clauses.add(cu);
                if (n.text == null || n.text.isEmpty()) {
                    continue;
                }
                List<Part> parts = splitWithOffsets(n.text, maxChunkChars);
                for (int i = 0; i < parts.size(); i++) {
                    Part part = parts.get(i);
                    int partNo = i + 1;
                    int absStart = n.start + part.start;
                    int absEnd = n.start + part.end;
                    String heading = partNo == 1
                            ? n.clauseNo + (n.title == null || n.title.isBlank() ? "" : "（" + n.title + "）")
                            : n.clauseNo + "（续" + (partNo - 1) + "）";
                    order++;
                    chunks.add(new ChunkUnit(n.key + ":p" + partNo, n.key, n.clauseNo, "clause",
                            partNo, heading, part.text, part.text.length(), n.path,
                            absStart, absEnd, blockPage(absStart), blockLine(absStart),
                            locator(absStart, absEnd), Hashes.sha256(part.text), true));
                }
                continue;
            }
            order++;
            String unitType;
            boolean citable;
            switch (n.type) {
                case CHAPTER, APPENDIX -> {
                    unitType = "chapter";
                    citable = false;
                }
                case SECTION -> {
                    unitType = "section";
                    citable = false;
                }
                case TABLE -> {
                    unitType = "table";
                    citable = true;
                }
                case PREAMBLE -> {
                    unitType = "preamble";
                    citable = true;
                }
                default -> {
                    unitType = "paragraph";
                    citable = true;
                }
            }
            String key = unitType + ":" + order;
            chunks.add(new ChunkUnit(key, n.ownerClauseKey, null, unitType, 1,
                    headingOf(n.text), n.text, n.text == null ? 0 : n.text.length(), n.path,
                    n.start, n.end, n.page, n.line, locator(n.start, n.end),
                    Hashes.sha256(n.text), citable));
        }
        return chunks;
    }

    private static String headingOf(String text) {
        if (text == null || text.isBlank()) {
            return "分片";
        }
        String line = text.lines().findFirst().orElse("分片").trim();
        return line.length() > 80 ? line.substring(0, 80) : line;
    }

    /** 单段限长：优先在句号/分号/换行处断开，切点不够靠后就硬切；保留相对偏移。 */
    static List<Part> splitWithOffsets(String piece, int max) {
        List<Part> out = new ArrayList<>();
        if (piece == null || piece.isEmpty()) {
            return out;
        }
        if (max <= 0 || piece.length() <= max) {
            int s = 0;
            int e = piece.length();
            while (s < e && Character.isWhitespace(piece.charAt(s))) s++;
            while (e > s && Character.isWhitespace(piece.charAt(e - 1))) e--;
            if (e > s) {
                out.add(new Part(s, e, piece.substring(s, e)));
            }
            return out;
        }
        int start = 0;
        while (start < piece.length()) {
            int end = Math.min(piece.length(), start + max);
            if (end < piece.length()) {
                int cut = Math.max(piece.lastIndexOf('。', end),
                        Math.max(piece.lastIndexOf('；', end), piece.lastIndexOf('\n', end)));
                if (cut > start + max / 2) {
                    end = cut + 1;
                }
            }
            int s = start;
            int e = end;
            while (s < e && Character.isWhitespace(piece.charAt(s))) s++;
            while (e > s && Character.isWhitespace(piece.charAt(e - 1))) e--;
            if (e > s) {
                out.add(new Part(s, e, piece.substring(s, e)));
            }
            start = end;
        }
        return out;
    }

    private String locator(int start, int end) {
        DocBlock b = blockAt(start);
        if (b == null) {
            return null;
        }
        DocLocator loc = new DocLocator(b.kind(), b.page(), b.line(), start, end,
                b.confidence(), b.style());
        return codec.toJson(loc);
    }

    private Integer blockPage(int offset) {
        DocBlock b = blockAt(offset);
        return b == null ? null : b.page();
    }

    private Integer blockLine(int offset) {
        DocBlock b = blockAt(offset);
        return b == null ? null : b.line();
    }

    private DocBlock blockAt(int offset) {
        if (blocks.isEmpty()) {
            return null;
        }
        int lo = 0;
        int hi = blocks.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (blocks.get(mid).charStart() <= offset) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (found < 0) {
            found = 0;
        }
        DocBlock b = blocks.get(found);
        if (offset >= b.charEnd() && found + 1 < blocks.size()) {
            b = blocks.get(found + 1);
        }
        return b;
    }

    // ---------------- 内部结构 ----------------

    record ScanResult(String mode, List<ClauseUnit> clauses, List<ChunkUnit> chunks,
                      List<String> warnings) {
    }

    record Part(int start, int end, String text) {
    }

    private enum NodeType {
        CLAUSE, CHAPTER, SECTION, APPENDIX, TABLE, PREAMBLE, PARAGRAPH
    }

    private record Heading(NodeType type, String text) {
    }

    private static final class Node {
        final NodeType type;
        String key;
        String clauseNo;
        String title;
        String text;
        String path;
        String ownerClauseKey;
        int start;
        int end;
        Integer page;
        Integer line;

        Node(NodeType type) {
            this.type = type;
        }
    }

    private static final class ClauseBuilder {
        final String clauseNo;
        final String title;
        final String clauseKey;
        final String path;
        final Integer page;
        final Integer line;
        final int contentStart;
        int contentEnd;

        ClauseBuilder(String clauseNo, String title, Slice s, int contentStart,
                      String path, String clauseKey) {
            this.clauseNo = clauseNo;
            this.title = title;
            this.clauseKey = clauseKey;
            this.path = path;
            this.page = s.page;
            this.line = s.line;
            this.contentStart = contentStart;
            // 同行的正文必须算进本条：只把 contentEnd 设成 contentStart 会让“第一条 内容。”变成空条款
            this.contentEnd = s.offsetOf(s.text.length());
        }

        void extend(Slice s) {
            contentEnd = s.offsetOf(s.text.length());
        }
    }

    private static final class SpanBuilder {
        final int start;
        int end;
        final Integer page;
        final Integer line;
        final String path;

        SpanBuilder(Slice s, String path) {
            this.start = s.start;
            this.end = s.endOffset();
            this.page = s.page;
            this.line = s.line;
            this.path = path;
        }

        void extend(Slice s) {
            end = s.endOffset();
        }
    }

    /**
     * 一行扫描文本。合并断行条号时，text 由两行拼接而成，joinAt/secondStart 负责把
     * 合并后的下标映射回原文偏移，保证 clause.content 仍是原文连续子串。
     */
    private static final class Slice {
        final String text;
        final int start;
        final int joinAt;
        final int secondStart;
        final Integer page;
        final Integer line;
        final boolean table;

        Slice(String text, int start, int joinAt, int secondStart,
              Integer page, Integer line, boolean table) {
            this.text = text;
            this.start = start;
            this.joinAt = joinAt;
            this.secondStart = secondStart;
            this.page = page;
            this.line = line;
            this.table = table;
        }

        int offsetOf(int idx) {
            if (joinAt < 0) {
                return start + idx;
            }
            return idx < joinAt ? start + idx : secondStart + (idx - joinAt);
        }

        int endOffset() {
            return offsetOf(text.length());
        }
    }
}
