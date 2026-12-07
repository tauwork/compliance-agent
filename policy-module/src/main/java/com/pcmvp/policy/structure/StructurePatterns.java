package com.pcmvp.policy.structure;

import java.util.regex.Pattern;

/**
 * 政策结构识别用的正则常量。
 * <p>所有模式都锚定行首，避免把正文里的“参见第五条”误判为条款起点。
 * <p>章/节/条/项之外的内容一律视为正文，不在这里做语义判断。
 */
public final class StructurePatterns {

    private StructurePatterns() {
    }

    /** 中文/阿拉伯/全角数字，含“两” */
    static final String NUM = "[一二三四五六七八九十百零〇两\\d０-９]+";

    /**
     * 行首允许的空白。
     * <p>Java 默认的 {@code \s} 只含 ASCII 空白，匹配不到网页/PDF 常见的
     * U+3000（全角空格）与 U+2003（EM SPACE）；{@code \p{Z}} 正好覆盖这两类。
     */
    private static final String LEAD = "^[\\s\\p{Z}]*";

    /** 章/编：第一章 总则、第 2 编 ... */
    public static final Pattern CHAPTER = Pattern.compile(
            LEAD + "第\\s*" + NUM + "\\s*[章编]\\s*(.*)$");

    /** 节：第一节 一般规定 */
    public static final Pattern SECTION = Pattern.compile(
            LEAD + "第\\s*" + NUM + "\\s*节\\s*(.*)$");

    /**
     * 条：第1条、第 1 条、第一条、第五条之一。
     * <p>group(1)=条号原文（含“第/条”），group(2)=紧跟的（标题）。
     */
    public static final Pattern ARTICLE = Pattern.compile(
            LEAD + "(第\\s*" + NUM + "\\s*条(?:\\s*之\\s*[一二三四五六七八九十]+)?)\\s*"
                    + "(?:[（(]([^）)]{1,60})[）)])?");

    /** 一、总则 */
    public static final Pattern ITEM_CN = Pattern.compile(
            LEAD + "([一二三四五六七八九十]+)\\s*、\\s*(.*)$");

    /** （一）一般规定 */
    public static final Pattern ITEM_PAREN = Pattern.compile(
            LEAD + "[（(]([一二三四五六七八九十]+)[）)]\\s*(.*)$");

    /** 1. / 1.1 / 1、 */
    public static final Pattern ITEM_NUM = Pattern.compile(
            LEAD + "(\\d+(?:\\.\\d+)*)\\s*[、.．]\\s*(.*)$");

    /** 顶层数字项：只认 1、 1. 1．，不认 1.1（子项拼进正文） */
    public static final Pattern ITEM_NUM_TOP = Pattern.compile(
            LEAD + "(\\d+)\\s*[、.．]\\s*(.*)$");

    /** 目录行：点线/省略号 + 行尾页码 */
    public static final Pattern TOC = Pattern.compile(
            ".*(?:\\.{3,}|…{2,}|·{3,})\\s*\\d+\\s*$");

    /** 附件/附录：附件1、附录 A、附件：... */
    public static final Pattern APPENDIX = Pattern.compile(
            LEAD + "(附件|附录)\\s*[A-Za-z一二三四五六七八九十\\d]*\\s*[:：]?\\s*(.*)$");

    /** PDF 断行条号：上一行以“第五”结尾，下一行以“条”开头 */
    public static final Pattern BROKEN_ARTICLE_TAIL = Pattern.compile(
            "第\\s*" + NUM + "\\s*$");

    public static final Pattern BROKEN_ARTICLE_HEAD = Pattern.compile(LEAD + "条");

    public static boolean isChapter(String line) {
        return line != null && CHAPTER.matcher(line).matches();
    }

    public static boolean isSection(String line) {
        return line != null && SECTION.matcher(line).matches();
    }

    public static boolean isAppendix(String line) {
        return line != null && APPENDIX.matcher(line).matches();
    }

    public static boolean isToc(String line) {
        return line != null && TOC.matcher(line).matches();
    }
}
