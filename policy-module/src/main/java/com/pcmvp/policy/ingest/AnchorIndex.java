package com.pcmvp.policy.ingest;

import com.pcmvp.policy.ingest.model.DocBlock;
import com.pcmvp.policy.ingest.model.DocLocator;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本 → 原文位置的映射索引。
 * <p>做法：把全文与片段都做一次"空白归一"，在归一化全文里顺序查找（游标只前进）。
 * 之所以要归一化：{@code DecomposeService.structuring()} 会把条款内容里的连续空白压成单空格，
 * 用原文精确匹配必然失败；而 chunk 侧是 trim 后的子串，精确匹配本可成功，归一化后两者统一。
 * <p>游标状态是实例级的，**一次调用一个实例**，不要跨线程共享。
 */
public final class AnchorIndex {

    public static final AnchorIndex EMPTY = new AnchorIndex("", List.of());

    private final List<DocBlock> blocks;
    private final String norm;
    private final int[] normToOrig;
    private int cursor;

    private AnchorIndex(String text, List<DocBlock> blocks) {
        this.blocks = blocks;
        StringBuilder buf = new StringBuilder(text == null ? 0 : text.length());
        int[] map = new int[text == null ? 0 : text.length()];
        int len = 0;
        if (text != null) {
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (Character.isWhitespace(c)) {
                    if (len == 0 || buf.charAt(len - 1) == ' ') {
                        continue;
                    }
                    buf.append(' ');
                } else {
                    buf.append(c);
                }
                map[len++] = i;
            }
        }
        this.norm = buf.toString();
        this.normToOrig = map;
    }

    public static AnchorIndex of(String text, List<DocBlock> blocks) {
        if (text == null || text.isEmpty() || blocks == null || blocks.isEmpty()) {
            return EMPTY;
        }
        return new AnchorIndex(text, blocks);
    }

    public boolean isEmpty() {
        return blocks.isEmpty() || norm.isEmpty();
    }

    public DocLocator locate(String snippet) {
        if (isEmpty() || snippet == null) {
            return null;
        }
        String ns = normalize(snippet);
        if (ns.isEmpty()) {
            return null;
        }
        int pos = norm.indexOf(ns, Math.max(0, cursor));
        if (pos < 0) {
            // 顺序异常时允许回退一次全局查找，拿到页码比"顺序纯净"更重要
            pos = norm.indexOf(ns);
        }
        if (pos < 0) {
            return null;
        }
        cursor = pos + ns.length();
        int start = normToOrig[pos];
        int end = normToOrig[pos + ns.length() - 1] + 1;
        DocBlock block = blockAt(start);
        if (block == null) {
            return null;
        }
        return new DocLocator(block.kind(), block.page(), block.line(), start, end,
                block.confidence(), block.style());
    }

    public List<DocLocator> locateAll(List<String> snippets) {
        List<DocLocator> out = new ArrayList<>(snippets == null ? 0 : snippets.size());
        if (snippets == null) {
            return out;
        }
        for (String s : snippets) {
            out.add(locate(s));
        }
        return out;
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
        DocBlock block = blocks.get(found);
        // 偏移落在块间分隔符上时，归到下一块（下一页/下一段）更符合直觉
        if (offset >= block.charEnd() && found + 1 < blocks.size()) {
            block = blocks.get(found + 1);
        }
        // 空块（页分隔）本身没有内容，往后找第一个有实质内容的块
        if (block.isEmpty()) {
            for (int i = found + 1; i < blocks.size(); i++) {
                if (!blocks.get(i).isEmpty()) {
                    return blocks.get(i);
                }
            }
        }
        return block;
    }

    static String normalize(String s) {
        StringBuilder buf = new StringBuilder(s.length());
        boolean lastSpace = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!lastSpace) {
                    buf.append(' ');
                    lastSpace = true;
                }
            } else {
                buf.append(c);
                lastSpace = false;
            }
        }
        while (buf.length() > 0 && buf.charAt(buf.length() - 1) == ' ') {
            buf.setLength(buf.length() - 1);
        }
        return buf.toString();
    }
}
