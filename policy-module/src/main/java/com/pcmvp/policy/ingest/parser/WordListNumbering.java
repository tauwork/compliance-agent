package com.pcmvp.policy.ingest.parser;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFAbstractNum;
import org.apache.poi.xwpf.usermodel.XWPFNumbering;
import org.apache.poi.xwpf.usermodel.XWPFNum;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNum;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTNumPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 还原 Word 自动编号为字面文本。
 * <p>Word 的"（一）/1./a."等多级列表编号不存储在正文里，而是由 {@code numbering.xml} 的
 * {@code numFmt + lvlText} 在显示时计算；普通文本抽取（含 LibreOffice 纯文本导出）会整段丢掉
 * 编号标记，导致下游按"（一）（二）"切条时漏项。本类按 body 段落顺序为每个
 * {@code numPr} 段落维护计数器，并用 lvlText 模板渲染出编号前缀。
 * <p>覆盖通用能力：decimal / chineseCounting(Thousand) / chineseLegalSimplified /
 * upper-lowerLetter / upper-lowerRoman / none / bullet；支持 {@code w:start}、
 * 高阶段落重启低阶计数。
 * <p>已知不覆盖：编号继承自段落样式（style 里的 numPr）、表格单元格内编号、
 * {@code w:lvlOverride/w:startOverride}（poi-ooxml-lite 无该 schema，遇到时按基础
 * abstractNum 定义计数）；遇到时行为是安全回退，与旧行为一致或近似。
 */
public final class WordListNumbering {

    private static final int MAX_LEVELS = 9;
    private static final Pattern PLACEHOLDER = Pattern.compile("%([1-9])");
    private static final int LEVEL_INDEX_BASE = 1;

    private final XWPFDocument doc;
    /** numId -> abstractNumId + 级别覆盖；惰性构建（无编号文档零开销）。 */
    private volatile Map<BigInteger, NumRef> refs;
    /** numId -> 各级计数器；随段落遍历逐个推进。 */
    private final Map<BigInteger, int[]> counters = new HashMap<>();

    private WordListNumbering(XWPFDocument doc) {
        this.doc = doc;
    }

    public static WordListNumbering of(XWPFDocument doc) {
        return new WordListNumbering(doc);
    }

    /**
     * 返回该段落的编号前缀（如 "（一）"、"2."），无编号/不渲染返回 {@code null}。
     * 空段落不渲染（Word 中空行也不显示编号）。
     */
    public String prefix(XWPFParagraph p) {
        if (p == null || p.getText() == null || p.getText().isBlank()) {
            return null;
        }
        BigInteger numId = p.getNumID();
        if (numId == null || numId.signum() <= 0) {
            return null;
        }
        NumRef ref = refs().get(numId);
        if (ref == null) {
            return null;
        }
        int ilvl = clampLevel(ilvlOf(p));
        int[] c = counters.computeIfAbsent(numId, k -> new int[MAX_LEVELS]);
        for (int i = ilvl + 1; i < MAX_LEVELS; i++) {
            c[i] = 0;
        }
        Level level = ref.level(ilvl);
        c[ilvl] = c[ilvl] == 0 ? Math.max(level.start(), 1) : c[ilvl] + 1;
        String fmt = level.numFmt();
        if (fmt == null || fmt.equals("none") || fmt.equals("bullet")) {
            return null;
        }
        String template = level.lvlText();
        if (template == null || template.isBlank()) {
            return null;
        }
        return render(template, ref, c, fmt, ilvl);
    }

    /** 模板里的 %k 引用第 k 级（k 从 1 起）；未出现过的级别取其 start 值。 */
    private String render(String template, NumRef ref, int[] c, String ownFmt, int ownIlvl) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder(template.length());
        while (m.find()) {
            int idx = Integer.parseInt(m.group(1)) - LEVEL_INDEX_BASE;
            String replacement;
            if (idx == ownIlvl) {
                replacement = format(c[idx], ownFmt);
            } else if (idx >= 0 && idx < MAX_LEVELS) {
                int v = c[idx] > 0 ? c[idx] : Math.max(ref.level(idx).start(), 1);
                replacement = format(v, ref.level(idx).numFmt());
            } else {
                replacement = "";
            }
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    static String format(int value, String numFmt) {
        String fmt = numFmt == null ? "" : numFmt;
        return switch (fmt) {
            case "chineseCounting", "chineseCountingThousand", "chineseCountingEleven" ->
                    chinese(value, false);
            case "chineseLegalSimplified" -> chinese(value, true);
            case "lowerLetter" -> letters(value, false);
            case "upperLetter" -> letters(value, true);
            case "lowerRoman" -> roman(value, false);
            case "upperRoman" -> roman(value, true);
            case "decimal", "decimalZero", "decimalEnclosedCircle", "" -> Integer.toString(value);
            default -> Integer.toString(value);
        };
    }

    /** 中文编号（一~九千九百九十九）；十位不写"一"（10→十，110→一百一十），超出范围回退数字。 */
    static String chinese(int value, boolean legal) {
        if (value <= 0 || value >= 10000) {
            return Integer.toString(value);
        }
        char[] digits = legal ? "零壹贰叁肆伍陆柒捌玖".toCharArray() : "零一二三四五六七八九".toCharArray();
        String[] units = legal ? new String[]{"", "拾", "佰", "仟"} : new String[]{"", "十", "百", "千"};
        String s = Integer.toString(value);
        StringBuilder sb = new StringBuilder();
        boolean pendingZero = false;
        for (int i = 0; i < s.length(); i++) {
            int d = s.charAt(i) - '0';
            int weight = s.length() - 1 - i;
            if (d == 0) {
                pendingZero = sb.length() > 0;
                continue;
            }
            if (pendingZero) {
                sb.append(digits[0]);
                pendingZero = false;
            }
            if (!(d == 1 && weight == 1 && sb.isEmpty())) {
                sb.append(digits[d]);
            }
            sb.append(units[weight]);
        }
        return sb.toString();
    }

    static String letters(int value, boolean upper) {
        if (value <= 0) {
            return Integer.toString(value);
        }
        StringBuilder sb = new StringBuilder();
        int v = value;
        while (v > 0) {
            v--;
            sb.insert(0, (char) ('a' + v % 26));
            v /= 26;
        }
        return upper ? sb.toString().toUpperCase() : sb.toString();
    }

    static String roman(int value, boolean upper) {
        if (value <= 0 || value >= 4000) {
            return Integer.toString(value);
        }
        int[][] table = {{1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1}};
        String[] symbols = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        int v = value;
        for (int i = 0; i < symbols.length; i++) {
            while (v >= table[0][i]) {
                sb.append(symbols[i]);
                v -= table[0][i];
            }
        }
        return upper ? sb.toString() : sb.toString().toLowerCase();
    }

    private int ilvlOf(XWPFParagraph p) {
        if (!p.getCTP().isSetPPr()) {
            return 0;
        }
        CTNumPr numPr = p.getCTP().getPPr().getNumPr();
        if (numPr == null || !numPr.isSetIlvl() || numPr.getIlvl() == null) {
            return 0;
        }
        return numPr.getIlvl().getVal().intValue();
    }

    private static int clampLevel(int ilvl) {
        if (ilvl < 0) {
            return 0;
        }
        return Math.min(ilvl, MAX_LEVELS - 1);
    }

    private Map<BigInteger, NumRef> refs() {
        Map<BigInteger, NumRef> m = refs;
        if (m != null) {
            return m;
        }
        synchronized (this) {
            if (refs == null) {
                refs = buildRefs();
            }
            return refs;
        }
    }

    private Map<BigInteger, NumRef> buildRefs() {
        Map<BigInteger, NumRef> m = new HashMap<>();
        XWPFNumbering numbering = doc.getNumbering();
        if (numbering == null) {
            return m;
        }
        try {
            Map<BigInteger, Map<Integer, Level>> abstracts = new HashMap<>();
            for (XWPFAbstractNum abs : numbering.getAbstractNums()) {
                CTAbstractNum ct = abs.getCTAbstractNum();
                Map<Integer, Level> levels = new HashMap<>();
                for (int i = 0; i < ct.sizeOfLvlArray(); i++) {
                    CTLvl lvl = ct.getLvlArray(i);
                    // CT_Lvl 的 ilvl 是 ST_DecimalNumber 属性，getIlvl() 直接返回 BigInteger
                    int ilvl = lvl.getIlvl() == null ? i : lvl.getIlvl().intValue();
                    String fmt = lvl.getNumFmt() == null ? null : lvl.getNumFmt().getVal().toString();
                    String text = lvl.getLvlText() == null ? null : lvl.getLvlText().getVal();
                    int start = lvl.getStart() == null ? 1 : lvl.getStart().getVal().intValue();
                    levels.put(ilvl, new Level(fmt, text, start));
                }
                abstracts.put(ct.getAbstractNumId(), levels);
            }
            for (XWPFNum num : numbering.getNums()) {
                CTNum ct = num.getCTNum();
                if (ct.getAbstractNumId() == null) {
                    continue;
                }
                // w:lvlOverride（含 startOverride）在 poi-ooxml-lite 中没有 schema 类，不支持；
                // 直接使用 abstractNum 的基础级别定义
                Map<Integer, Level> levels = abstracts.getOrDefault(
                        ct.getAbstractNumId().getVal(), Map.of());
                m.put(ct.getNumId() == null ? BigInteger.valueOf(-1) : ct.getNumId(),
                        new NumRef(levels));
            }
        } catch (Exception e) {
            // 编号表异常时不中断解析：退回旧行为（无前缀）
            return Map.of();
        }
        return m;
    }

    private record NumRef(Map<Integer, Level> levels) {
        Level level(int ilvl) {
            Level l = levels.get(ilvl);
            return l == null ? Level.DEFAULT : l;
        }
    }

    private record Level(String numFmt, String lvlText, int start) {
        static final Level DEFAULT = new Level("decimal", "%1.", 1);
    }
}
