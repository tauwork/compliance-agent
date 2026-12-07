package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.model.DocBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * PDF 文本层页脚清洗。
 *
 * <p>PDF 抽取后，每页底部的页码（如 {@code / 7 /}）会作为独立行混进正文；当页码恰好落在
 * 一条跨页语句中间时，还会把词语切断（如「评 / 9 / 估」）。本类在进入
 * {@code StructureScanner} 之前做三件事：
 * <ul>
 *   <li>删除页码行，并把页码前后的两行直接拼接，复原被切断的词；</li>
 *   <li>删除「（此页无正文）」这类占位行；</li>
 *   <li>删除「（联系人：…）」落款联系行。</li>
 * </ul>
 * <p>输出同时重建 {@link DocBlock} 的字符区间，保证 clause.content 仍是清洗后全文的连续子串。
 * <p>只对 PDF 文本使用；粘贴全文/Word 不经过这里，避免误删正文里的斜杠编号。
 */
public final class PdfTextNoiseCleaner {

    /** 页码行：/ 7 /、第 7 页、第 7 页 / 共 16 页 */
    private static final Pattern PAGE_FOOTER = Pattern.compile(
            "^\\s*(?:/\\s*\\d+\\s*/|第\\s*\\d+\\s*页(?:\\s*[/／]?\\s*共\\s*\\d+\\s*页)?)\\s*$");

    /** 版记占位：单独一页只写「（此页无正文）」 */
    private static final Pattern BLANK_PAGE_NOTE = Pattern.compile(
            "^\\s*[（(]\\s*此页无正文\\s*[）)]\\s*$");

    /** 通知落款联系人行：（联系人：李成和，电话：83938613） */
    private static final Pattern CONTACT = Pattern.compile(
            "^\\s*[（(]\\s*联系人\\s*[:：].*[）)]?\\s*$");

    private PdfTextNoiseCleaner() {
    }

    public record Cleaned(String text, List<DocBlock> blocks) {
    }

    /**
     * @param text   原文；仅当 blocks 为空时原样返回，正常 PDF 以 blocks 重建
     * @param blocks 解析器输出的保序块
     */
    public static Cleaned clean(String text, List<DocBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return new Cleaned(text == null ? "" : text, List.of());
        }
        List<LineToken> kept = new ArrayList<>();
        // 页码行被删掉后，下一行要和上一行直接拼接，否则「评」「估」之间会留下换行
        boolean glueNext = false;
        boolean seenContent = false;
        for (DocBlock block : blocks) {
            if (block == null || DocBlock.KIND_PAGE_BREAK.equals(block.kind())) {
                continue;
            }
            if (DocBlock.KIND_TABLE.equals(block.kind())) {
                kept.add(new LineToken(block.text() == null ? "" : block.text(), block, false));
                seenContent = true;
                glueNext = false;
                continue;
            }
            String body = block.text() == null ? "" : block.text();
            int start = 0;
            while (start <= body.length()) {
                int nl = body.indexOf('\n', start);
                String line = nl < 0 ? body.substring(start) : body.substring(start, nl);
                if (PAGE_FOOTER.matcher(line).matches()) {
                    glueNext = true;
                } else if (BLANK_PAGE_NOTE.matcher(line).matches() || CONTACT.matcher(line).matches()) {
                    // 占位行/联系人行是页脚噪声，不参与正文；同时断开粘合，避免把落款和下一页标题连成一行
                    glueNext = false;
                } else if (line.isBlank()) {
                    // 页码后的空行是页脚换行残留，必须丢掉才能复原跨页词；
                    // 其余空行保留为段落边界，避免无条号的 PDF 被压成一整段
                    if (!glueNext && seenContent) {
                        kept.add(new LineToken("", block, false));
                    }
                } else {
                    kept.add(new LineToken(line, block, glueNext));
                    seenContent = true;
                    glueNext = false;
                }
                if (nl < 0) {
                    break;
                }
                start = nl + 1;
            }
        }
        return render(kept);
    }

    private static Cleaned render(List<LineToken> kept) {
        StringBuilder out = new StringBuilder();
        List<DocBlock> outBlocks = new ArrayList<>();
        for (LineToken token : kept) {
            if (out.length() > 0 && !token.glue) {
                out.append('\n');
            }
            int start = out.length();
            out.append(token.text);
            outBlocks.add(new DocBlock(token.text, token.source.kind(), token.source.page(),
                    token.source.line(), token.source.style(), token.source.confidence(),
                    start, out.length()));
        }
        return new Cleaned(out.toString(), List.copyOf(outBlocks));
    }

    private record LineToken(String text, DocBlock source, boolean glue) {
    }
}
