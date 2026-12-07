package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.TextNormalizer;
import com.pcmvp.policy.ingest.model.DocBlock;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PDF 文本层页眉页脚清洗。
 *
 * <p>PDF 抽取后，每页底部/顶部的页码、日期标题、网页 URL 会作为独立行混进正文；当页码恰好落在
 * 一条跨页语句中间时，还会把词语切断（如「评 / 9 / 估」）。本类在进入
 * {@code StructureScanner} 之前做四件事：
 * <ul>
 *   <li>删除页码行，并把页码前后的两行直接拼接，复原被切断的词；</li>
 *   <li>删除跨页重复的页眉/页脚（如「2024/2/4 09:31 某办法」、URL + 1/14）；</li>
 *   <li>删除「（此页无正文）」这类占位行；</li>
 *   <li>删除「（联系人：…）」落款联系行。</li>
 * </ul>
 * <p>输出同时重建 {@link DocBlock} 的字符区间，保证 clause.content 仍是清洗后全文的连续子串。
 * <p>只对 PDF 文本使用；粘贴全文/Word 不经过这里，避免误删正文里的斜杠编号。
 */
public final class PdfTextNoiseCleaner {

    /** 页码行：/ 7 /、第 7 页、第 7 页 / 共 16 页 */
    private static final Pattern PAGE_FOOTER = Pattern.compile(
            "^[\\s\\p{Z}]*(?:/\\s*\\d+\\s*/|第\\s*\\d+\\s*页(?:\\s*[/／]?\\s*共\\s*\\d+\\s*页)?)[\\s\\p{Z}]*$");

    /** 版记占位：单独一页只写「（此页无正文）」 */
    private static final Pattern BLANK_PAGE_NOTE = Pattern.compile(
            "^[\\s\\p{Z}]*[（(]\\s*此页无正文\\s*[）)][\\s\\p{Z}]*$");

    /** 通知落款联系人行：（联系人：李成和，电话：83938613） */
    private static final Pattern CONTACT = Pattern.compile(
            "^[\\s\\p{Z}]*[（(]\\s*联系人\\s*[:：].*[）)]?[\\s\\p{Z}]*$");

    /** 网页打印头：2024/2/4 09:31 标题 */
    private static final Pattern DATE_TIME_HEADER = Pattern.compile(
            "^[\\s\\p{Z}]*\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}\\s+\\d{1,2}:\\d{2}(?::\\d{2})?\\s+\\S.*$");

    /** 网页打印脚：域名/URL + 页码，如 szfb.sz.gov.cn/... 1/14 */
    private static final Pattern URL_PAGE_FOOTER = Pattern.compile(
            "^[\\s\\p{Z}]*(?:https?://)?(?:[\\w-]+\\.)+[A-Za-z]{2,}(?:/\\S*)?\\s+\\d+\\s*/\\s*\\d+[\\s\\p{Z}]*$",
            Pattern.CASE_INSENSITIVE);

    /**
     * 网页末尾的站点导航/备案信息。只在文末附近命中时才截断，
     * 避免正文里正常出现“相关政策法规”时误删。
     */
    private static final Pattern WEB_FOOTER_START = Pattern.compile(
            "^[\\s\\p{Z}]*(?:相关政策法规\\s*[/／]\\s*解读|网站概况|网站声明|网站地图|网站标识码|网站备案号|公安备案号)");

    /** 公文版记：信息公开选项、抄送、印发日期，通常紧跟在最后一条之后。 */
    private static final Pattern DOCUMENT_TAIL_START = Pattern.compile(
            "^[\\s\\p{Z}]*(?:信息公开选项|抄送|主题词|印发日期)[:：]"
                    + "|^[\\s\\p{Z}]*\\S{2,40}\\s+\\d{4}\\s*年\\s*\\d{1,2}\\s*月\\s*\\d{1,2}\\s*日\\s*印发[\\s\\p{Z}]*$");

    /** 新章节/新条款/新列表项：跨页时不能被上一页最后一行粘住。 */
    private static final Pattern BLOCK_START = Pattern.compile(
            "^[\\s\\p{Z}]*(?:第\\s*[一二三四五六七八九十百零〇两\\d]+\\s*[条章节编]"
                    + "|附件|附录|[一二三四五六七八九十]+\\s*、"
                    + "|[（(][一二三四五六七八九十]+[）)]|\\d+\\s*[、.．])");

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
        List<RawLine> raw = flatten(blocks);
        PageNoise noise = detectPageNoise(raw);
        List<LineToken> kept = new ArrayList<>();
        // 页码/页脚行被删掉后，下一行要和上一行直接拼接，否则「评」「估」之间会留下换行
        boolean glueNext = false;
        boolean seenContent = false;
        for (int i = 0; i < raw.size(); i++) {
            RawLine line = raw.get(i);
            if (line.table()) {
                kept.add(new LineToken(line.text(), line.source(), false));
                seenContent = true;
                glueNext = false;
                continue;
            }
            // 页眉是页面顶部噪声：删掉但不改变跨页粘合状态，避免上一页的正文被硬断
            if (noise.headers().contains(i)) {
                continue;
            }
            // 页脚是页面底部噪声：与旧逻辑一致，下一行要粘回上一行
            if (noise.footers().contains(i)) {
                glueNext = true;
                continue;
            }
            String body = line.text();
            if (PAGE_FOOTER.matcher(body).matches()) {
                glueNext = true;
            } else if (BLANK_PAGE_NOTE.matcher(body).matches() || CONTACT.matcher(body).matches()) {
                // 占位行/联系人行是页脚噪声，不参与正文；同时断开粘合，避免把落款和下一页标题连成一行
                glueNext = false;
            } else if (body.isBlank()) {
                // 页码后的空行是页脚换行残留，必须丢掉才能复原跨页词；
                // 其余空行保留为段落边界，避免无条号的 PDF 被压成一整段
                if (!glueNext && seenContent) {
                    kept.add(new LineToken("", line.source(), false));
                }
            } else {
                // 上一页页脚被删后通常要粘回下一行；但如果下一行是新的条/章/列表项，
                // 说明页边界正好落在结构边界上，必须保留换行，否则条号会被粘进上一句。
                boolean glue = glueNext && !BLOCK_START.matcher(body).find();
                kept.add(new LineToken(body, line.source(), glue));
                seenContent = true;
                glueNext = false;
            }
        }
        return render(dropWebFooterTail(kept));
    }

    /** 文末站点导航/备案信息不是政策正文，命中后从该行截断。 */
    private static List<LineToken> dropWebFooterTail(List<LineToken> kept) {
        int floor = Math.max(0, kept.size() - 30);
        // 从文末候选区里取“最早”的站点标记，避免只截掉最后一行备案号、把上面的导航留下来
        for (int i = floor; i < kept.size(); i++) {
            String text = kept.get(i).text;
            if (!text.isBlank()
                    && (WEB_FOOTER_START.matcher(text).find()
                    || DOCUMENT_TAIL_START.matcher(text).find())) {
                return new ArrayList<>(kept.subList(0, i));
            }
        }
        return kept;
    }

    private static List<RawLine> flatten(List<DocBlock> blocks) {
        List<RawLine> out = new ArrayList<>();
        for (DocBlock block : blocks) {
            if (block == null || DocBlock.KIND_PAGE_BREAK.equals(block.kind())) {
                continue;
            }
            if (DocBlock.KIND_TABLE.equals(block.kind())) {
                out.add(new RawLine(block.text() == null ? "" : block.text(), block, true));
                continue;
            }
            String body = block.text() == null ? "" : block.text();
            int start = 0;
            while (start <= body.length()) {
                int nl = body.indexOf('\n', start);
                String line = nl < 0 ? body.substring(start) : body.substring(start, nl);
                out.add(new RawLine(line, block, false));
                if (nl < 0) {
                    break;
                }
                start = nl + 1;
            }
        }
        return out;
    }

    /**
     * 找出跨页重复的页眉/页脚。
     * <p>只比较每页第一行/最后一行，并要求至少 3 页、且达到页数的一半才删除，
     * 避免把正文里恰好重复的条目（如材料清单）误删。
     */
    private static PageNoise detectPageNoise(List<RawLine> raw) {
        Map<Integer, List<Integer>> byPage = new LinkedHashMap<>();
        for (int i = 0; i < raw.size(); i++) {
            RawLine line = raw.get(i);
            Integer page = line.source() == null ? null : line.source().page();
            if (page != null && !line.table() && !line.text().isBlank()) {
                byPage.computeIfAbsent(page, k -> new ArrayList<>()).add(i);
            }
        }
        if (byPage.size() < 2) {
            return PageNoise.EMPTY;
        }
        int minRepeat = Math.max(3, (int) Math.ceil(byPage.size() * 0.5));
        Map<String, Integer> firstCounts = new LinkedHashMap<>();
        Map<String, Integer> lastCounts = new LinkedHashMap<>();
        for (List<Integer> indexes : byPage.values()) {
            firstCounts.merge(key(raw.get(indexes.get(0)).text()), 1, Integer::sum);
            lastCounts.merge(key(raw.get(indexes.get(indexes.size() - 1)).text()), 1, Integer::sum);
        }
        Set<Integer> headers = new HashSet<>();
        Set<Integer> footers = new HashSet<>();
        for (List<Integer> indexes : byPage.values()) {
            int first = indexes.get(0);
            int last = indexes.get(indexes.size() - 1);
            String firstText = raw.get(first).text();
            String lastText = raw.get(last).text();
            if (firstCounts.getOrDefault(key(firstText), 0) >= minRepeat
                    || DATE_TIME_HEADER.matcher(firstText).matches()) {
                headers.add(first);
            }
            if (lastCounts.getOrDefault(key(lastText), 0) >= minRepeat
                    || URL_PAGE_FOOTER.matcher(lastText).matches()) {
                footers.add(last);
            }
        }
        return new PageNoise(headers, footers);
    }

    /** 把数字统一成 #，让「1/14」「2/14」「09:31」这类只差页码的页脚能归为同一类。 */
    private static String key(String text) {
        String normalized = TextNormalizer.normalize(text == null ? "" : text);
        return normalized.trim().replaceAll("\\s+", " ").replaceAll("\\d", "#");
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

    private record RawLine(String text, DocBlock source, boolean table) {
    }

    private record PageNoise(Set<Integer> headers, Set<Integer> footers) {
        static final PageNoise EMPTY = new PageNoise(Set.of(), Set.of());
    }

    private record LineToken(String text, DocBlock source, boolean glue) {
    }
}
