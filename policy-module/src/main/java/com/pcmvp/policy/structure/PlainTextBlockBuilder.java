package com.pcmvp.policy.structure;

import com.pcmvp.policy.ingest.model.DocBlock;

import java.util.ArrayList;
import java.util.List;

/**
 * 粘贴文本 → 行级 DocBlock。
 * <p>不做任何字符清洗：清洗会改变长度，让 charStart/charEnd 与 policy.sourceText 对不上，
 * 后续 clause.content 就不能保证是原文连续子串。空行保留为 text=""，作为段落边界。
 * <p>换行兼容 \r\n / \r / \n，偏移始终按原始字符串计算。
 */
public final class PlainTextBlockBuilder {

    private PlainTextBlockBuilder() {
    }

    public static List<DocBlock> build(String text) {
        List<DocBlock> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        int lineNo = 0;
        int start = 0;
        int i = 0;
        while (i <= text.length()) {
            boolean end = i == text.length();
            char c = end ? '\n' : text.charAt(i);
            if (end || c == '\n' || c == '\r') {
                String line = text.substring(start, i);
                out.add(new DocBlock(line, DocBlock.KIND_LINE, null, ++lineNo, null, null, start, i));
                if (!end && c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                start = i + 1;
            }
            i++;
        }
        return out;
    }
}
