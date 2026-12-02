package com.pcmvp.policy.search;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 嵌入专用切分：1 个 chunk → N 个 part，检索单元仍是 chunk。
 * <p>参数不写死：target_chars = max_tokens × 0.75，overlap = min(60, target/6)，
 * splitter_ver = "v1:" + max_tokens。换模型时切分边界自动跟着 max_tokens 变。
 * <p>边界优先级：段落 &gt; 句号/感叹号/问号/分号 &gt; 逗号/顿号 &gt; 硬切。
 * 三条硬约束：不切断“第X条 / （一）/ 数字 / 成对引号”。
 */
public final class EmbeddingSplitter {

    private static final Pattern CLAUSE = Pattern.compile("第[一二三四五六七八九十百零〇0-9]+条");
    private static final Pattern CN_ITEM = Pattern.compile("[（(][一二三四五六七八九十百零〇0-9]+[）)]");

    private EmbeddingSplitter() {
    }

    public record Part(int partNo, String text) {
    }

    public static int targetChars(int maxTokens) {
        int tokens = maxTokens <= 0 ? 512 : maxTokens;
        return Math.max(64, (int) Math.round(tokens * 0.75));
    }

    public static int overlapChars(int targetChars) {
        return Math.min(60, Math.max(0, targetChars / 6));
    }

    public static String splitterVersion(int maxTokens) {
        return "v1:" + (maxTokens <= 0 ? 512 : maxTokens);
    }

    public static List<Part> split(String content, String heading, int maxTokens) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        int target = targetChars(maxTokens);
        String prefix = headingPrefix(content, heading);
        int bodyTarget = Math.max(64, target - prefix.length());
        String text = content;
        if (text.length() <= bodyTarget) {
            return List.of(new Part(1, prefix + text.trim()));
        }
        int overlap = overlapChars(bodyTarget);
        List<Part> out = new ArrayList<>();
        int start = 0;
        int guard = 0;
        while (start < text.length() && guard++ < 100_000) {
            int hardEnd = Math.min(text.length(), start + bodyTarget);
            int end = hardEnd;
            if (hardEnd < text.length()) {
                end = boundary(text, start + Math.max(1, bodyTarget / 2), hardEnd);
                end = avoidUnsafeCut(text, start, end, hardEnd);
                if (end <= start) {
                    end = hardEnd;
                }
            }
            String body = text.substring(start, end).trim();
            if (!body.isEmpty()) {
                out.add(new Part(out.size() + 1, prefix + body));
            }
            if (end >= text.length()) {
                break;
            }
            int next = end - overlap;
            start = next > start ? next : end;
        }
        if (out.isEmpty()) {
            out.add(new Part(1, prefix + text.trim()));
        }
        return out;
    }

    private static String headingPrefix(String content, String heading) {
        if (heading == null || heading.isBlank()) return "";
        String h = heading.trim();
        String body = content.trim();
        // 结构层重建后的 chunk.content 已带条号/标题前缀；再拼 heading 会重复编码。
        if (h.equals(body) || body.startsWith(h) || h.length() >= 100) return "";
        return h + "\n";
    }

    /** 从 [min, hardEnd] 里找最靠后的自然边界；找不到返回 hardEnd。 */
    private static int boundary(String text, int min, int hardEnd) {
        int p = text.lastIndexOf("\n\n", hardEnd - 1);
        if (p >= min) return p + 2;
        for (int i = hardEnd - 1; i >= min; i--) {
            char c = text.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '；' || c == '!' || c == '?' || c == ';') {
                return i + 1;
            }
        }
        for (int i = hardEnd - 1; i >= min; i--) {
            char c = text.charAt(i);
            if (c == '，' || c == '、' || c == ',' || c == '\n') {
                return i + 1;
            }
        }
        return hardEnd;
    }

    /**
     * 把落点从“危险位置”挪开：条款号、括号编号、数字、百分号、成对引号内部。
     * 只在落点前三分之一之外回退，避免把段落切得过短。
     */
    private static int avoidUnsafeCut(String text, int start, int end, int hardEnd) {
        int floor = start + Math.max(1, (end - start) / 3);
        String window = text.substring(start, Math.min(text.length(), hardEnd + 20));

        int clause = crossingPattern(CLAUSE, window, end - start);
        if (clause >= 0) {
            int cut = start + clause;
            if (cut >= floor) end = cut;
        }
        int item = crossingPattern(CN_ITEM, window, end - start);
        if (item >= 0) {
            int cut = start + item;
            if (cut >= floor) end = cut;
        }

        // 数字/百分号：不要把 100000 或 50% 拦腰截断
        int digitsEnd = end;
        while (digitsEnd < text.length() && Character.isDigit(text.charAt(digitsEnd))) {
            digitsEnd++;
        }
        if (digitsEnd > end) {
            end = digitsEnd;
        }
        if (end < text.length() && (text.charAt(end) == '%' || text.charAt(end) == '％')) {
            end++;
        }

        // 成对引号：落点在引号内部时退回开引号之前
        String part = text.substring(start, end);
        int open = count(part, '“') + count(part, '「') + count(part, '『');
        int close = count(part, '”') + count(part, '」') + count(part, '』');
        if (open > close) {
            int lastOpen = Math.max(Math.max(text.lastIndexOf('“', end - 1), text.lastIndexOf('「', end - 1)),
                    text.lastIndexOf('『', end - 1));
            if (lastOpen >= floor) {
                end = lastOpen;
            }
        }
        return Math.max(start + 1, end);
    }

    /** 返回跨越落点的匹配起点（相对 window），没有返回 -1。 */
    private static int crossingPattern(Pattern p, String window, int cutAt) {
        Matcher m = p.matcher(window);
        while (m.find()) {
            if (m.start() < cutAt && m.end() > cutAt) {
                return m.start();
            }
        }
        return -1;
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) n++;
        }
        return n;
    }
}
