package com.pcmvp.policy.structure.parser;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 条内结构解析 profile。
 *
 * <p>编号体例、续行规则、引用/但书模式都放在这里；新增一种文档编号体例只改
 * {@code parser-profiles.yml}，不改 Java 解析器。
 *
 * <p>默认 profile 与 Phase 1 初始实现等价：
 * <ul>
 *   <li>ITEM：行首 {@code （一）}；</li>
 *   <li>SUBITEM：行首 {@code 1.} / {@code 1、}；</li>
 *   <li>续行：上一行以 {@code 。；;！？} 结尾才另起段落。</li>
 * </ul>
 */
public class ParserProfile {

    private String code;
    private String name;
    private String family = "lease";
    private String version = "1";

    private List<MarkerRule> itemRules = new ArrayList<>();
    private List<MarkerRule> subItemRules = new ArrayList<>();

    /** group 1 = 完整引用文本，group {@code num} = 编号数字。 */
    private List<String> itemReferenceRegexes = new ArrayList<>();

    private List<String> articleReferenceRegexes = new ArrayList<>();

    private List<String> provisoRegexes = new ArrayList<>();

    private String sentenceEndChars = "。；;！？";

    private transient volatile CompiledProfile compiled;

    public ParserProfile() {
    }

    public static ParserProfile leaseDefault() {
        ParserProfile p = new ParserProfile();
        p.code = "lease-default";
        p.name = "租赁政策默认（中文括号项 + 数字目）";
        p.family = "lease";
        p.version = "1";
        p.itemRules.add(new MarkerRule(DocumentNode.ITEM,
                "^\\s*(（(?<num>[一二三四五六七八九十]{1,3})）)\\s*", "num", "literal"));
        p.subItemRules.add(new MarkerRule(DocumentNode.SUBITEM,
                "^\\s*((?<num>\\d{1,2})[.、](?!\\d))\\s*", "num", "arabic"));
        p.itemReferenceRegexes.add("(（(?<num>[一二三四五六七八九十]{1,3})）)");
        p.articleReferenceRegexes.add("第([一二三四五六七八九十百零]{1,8})条");
        p.provisoRegexes.add("(但是?|除[^。；;]{0,40}外)");
        return p;
    }

    /** 18 号政策体例：数字括号项 {@code （1）}。 */
    public static ParserProfile leaseNumericParen() {
        ParserProfile p = leaseDefault().copy();
        p.code = "lease-numeric-paren";
        p.name = "租赁政策数字括号项";
        p.itemRules.add(new MarkerRule(DocumentNode.ITEM,
                "^\\s*(（(?<num>\\d{1,2})）)\\s*", "num", "literal"));
        p.itemReferenceRegexes.add("(（(?<num>\\d{1,2})）)");
        return p;
    }

    /** 圆圈数字目 {@code ①}。 */
    public static ParserProfile leaseCircled() {
        ParserProfile p = leaseDefault().copy();
        p.code = "lease-circled";
        p.name = "租赁政策圆圈数字目";
        p.subItemRules.add(new MarkerRule(DocumentNode.SUBITEM,
                "^\\s*((?<num>[①-⑳]))\\s*", "num", "literal"));
        return p;
    }

    /** 中文“第X项”体例。 */
    public static ParserProfile leaseArticleItem() {
        ParserProfile p = leaseDefault().copy();
        p.code = "lease-article-item";
        p.name = "租赁政策第X项";
        p.itemRules.add(new MarkerRule(DocumentNode.ITEM,
                "^\\s*(第(?<num>[一二三四五六七八九十]{1,3})项)\\s*", "num", "literal"));
        p.itemReferenceRegexes.add("(第(?<num>[一二三四五六七八九十]{1,3})项)");
        return p;
    }

    /** 组合体例：同时支持中文括号、数字括号、圆圈数字、第X项。 */
    public static ParserProfile leaseCombined() {
        ParserProfile p = leaseDefault().copy();
        p.code = "lease-combined";
        p.name = "租赁政策组合体例";
        p.itemRules.add(new MarkerRule(DocumentNode.ITEM,
                "^\\s*(（(?<num>\\d{1,2})）)\\s*", "num", "literal"));
        p.itemRules.add(new MarkerRule(DocumentNode.ITEM,
                "^\\s*(第(?<num>[一二三四五六七八九十]{1,3})项)\\s*", "num", "literal"));
        p.subItemRules.add(new MarkerRule(DocumentNode.SUBITEM,
                "^\\s*((?<num>[①-⑳]))\\s*", "num", "literal"));
        p.itemReferenceRegexes.add("(（(?<num>\\d{1,2})）)");
        p.itemReferenceRegexes.add("(第(?<num>[一二三四五六七八九十]{1,3})项)");
        return p;
    }

    public ParserProfile copy() {
        ParserProfile p = new ParserProfile();
        p.code = code;
        p.name = name;
        p.family = family;
        p.version = version;
        p.itemRules = new ArrayList<>(itemRules);
        p.subItemRules = new ArrayList<>(subItemRules);
        p.itemReferenceRegexes = new ArrayList<>(itemReferenceRegexes);
        p.articleReferenceRegexes = new ArrayList<>(articleReferenceRegexes);
        p.provisoRegexes = new ArrayList<>(provisoRegexes);
        p.sentenceEndChars = sentenceEndChars;
        return p;
    }

    public CompiledProfile compiled() {
        CompiledProfile local = compiled;
        if (local == null) {
            synchronized (this) {
                local = compiled;
                if (local == null) {
                    local = compile();
                    compiled = local;
                }
            }
        }
        return local;
    }

    private CompiledProfile compile() {
        List<CompiledMarkerRule> items = compileRules(itemRules, "itemRules");
        List<CompiledMarkerRule> subs = compileRules(subItemRules, "subItemRules");
        Set<Character> ends = new LinkedHashSet<>();
        for (char c : sentenceEndChars.toCharArray()) {
            ends.add(c);
        }
        return new CompiledProfile(code, version, items, subs,
                compilePatterns(itemReferenceRegexes, "itemReferenceRegexes"),
                compilePatterns(articleReferenceRegexes, "articleReferenceRegexes"),
                compilePatterns(provisoRegexes, "provisoRegexes"),
                ends);
    }

    private List<CompiledMarkerRule> compileRules(List<MarkerRule> rules, String field) {
        List<CompiledMarkerRule> out = new ArrayList<>();
        for (MarkerRule r : rules) {
            if (r.getRegex() == null || r.getRegex().isBlank()) {
                continue;
            }
            try {
                out.add(new CompiledMarkerRule(
                        r.getType() == null ? DocumentNode.ITEM : r.getType(),
                        Pattern.compile(r.getRegex()),
                        r.getNumGroup() == null || r.getNumGroup().isBlank() ? "num" : r.getNumGroup(),
                        r.getMarkerStyle() == null || r.getMarkerStyle().isBlank() ? "literal" : r.getMarkerStyle()));
            } catch (PatternSyntaxException e) {
                throw new IllegalStateException("invalid " + field + " regex in profile " + code + ": " + r.getRegex(), e);
            }
        }
        return out;
    }

    private List<Pattern> compilePatterns(List<String> regexes, String field) {
        List<Pattern> out = new ArrayList<>();
        for (String regex : regexes) {
            if (regex == null || regex.isBlank()) {
                continue;
            }
            try {
                out.add(Pattern.compile(regex));
            } catch (PatternSyntaxException e) {
                throw new IllegalStateException("invalid " + field + " regex in profile " + code + ": " + regex, e);
            }
        }
        return out;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
        this.compiled = null;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getFamily() {
        return family;
    }

    public void setFamily(String family) {
        this.family = family;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
        this.compiled = null;
    }

    public List<MarkerRule> getItemRules() {
        return itemRules;
    }

    public void setItemRules(List<MarkerRule> itemRules) {
        this.itemRules = itemRules == null ? new ArrayList<>() : itemRules;
        this.compiled = null;
    }

    public List<MarkerRule> getSubItemRules() {
        return subItemRules;
    }

    public void setSubItemRules(List<MarkerRule> subItemRules) {
        this.subItemRules = subItemRules == null ? new ArrayList<>() : subItemRules;
        this.compiled = null;
    }

    public List<String> getItemReferenceRegexes() {
        return itemReferenceRegexes;
    }

    public void setItemReferenceRegexes(List<String> itemReferenceRegexes) {
        this.itemReferenceRegexes = itemReferenceRegexes == null ? new ArrayList<>() : itemReferenceRegexes;
        this.compiled = null;
    }

    public List<String> getArticleReferenceRegexes() {
        return articleReferenceRegexes;
    }

    public void setArticleReferenceRegexes(List<String> articleReferenceRegexes) {
        this.articleReferenceRegexes = articleReferenceRegexes == null ? new ArrayList<>() : articleReferenceRegexes;
        this.compiled = null;
    }

    public List<String> getProvisoRegexes() {
        return provisoRegexes;
    }

    public void setProvisoRegexes(List<String> provisoRegexes) {
        this.provisoRegexes = provisoRegexes == null ? new ArrayList<>() : provisoRegexes;
        this.compiled = null;
    }

    public String getSentenceEndChars() {
        return sentenceEndChars;
    }

    public void setSentenceEndChars(String sentenceEndChars) {
        this.sentenceEndChars = sentenceEndChars;
        this.compiled = null;
    }
}
