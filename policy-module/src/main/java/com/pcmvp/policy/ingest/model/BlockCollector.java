package com.pcmvp.policy.ingest.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 把解析器吐出的片段按顺序拼成全文，并同步记录每段在全文中的半开区间。
 * <p>块之间以单个 {@code \n} 连接；源文本里的空行会作为空块保留，从而在全文里留下
 * {@code \n\n}，保证 {@code PolicyDocService.split()} 的"按空行切段"回退逻辑仍然有效。
 */
public final class BlockCollector {

    private final List<DocBlock> blocks = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();
    private final int maxChars;

    public BlockCollector(int maxChars) {
        this.maxChars = maxChars;
    }

    public void add(String raw, String kind, Integer page, Integer line, String style, Float confidence) {
        String s = clean(raw);
        if (text.length() > 0) {
            text.append('\n');
        }
        int start = text.length();
        text.append(s);
        blocks.add(new DocBlock(s, kind, page, line, style, confidence, start, text.length()));
        if (text.length() > maxChars) {
            throw new DocumentParseException("文本超过上限（" + maxChars + " 字符），请拆分后分批上传");
        }
    }

    public int length() {
        return text.length();
    }

    public boolean isEmpty() {
        return text.toString().isBlank();
    }

    public ParsedDocument build(DocMeta meta) {
        return new ParsedDocument(text.toString(), List.copyOf(blocks), meta);
    }

    /** 去掉控制字符与行尾空白：既让文本可比，又不破坏块内换行带来的偏移。 */
    public static String clean(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = raw.replace("\r\n", "\n").replace('\r', '\n')
                .replace("\u0000", "").replace("\uFEFF", "")
                .replace("\u000B", "").replace("\u000C", "");
        String[] lines = s.split("\n", -1);
        if (lines.length == 1) {
            return stripTrailing(lines[0]);
        }
        StringBuilder buf = new StringBuilder(s.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                buf.append('\n');
            }
            buf.append(stripTrailing(lines[i]));
        }
        return buf.toString();
    }

    private static String stripTrailing(String line) {
        int end = line.length();
        while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) {
            end--;
        }
        return end == line.length() ? line : line.substring(0, end);
    }
}
