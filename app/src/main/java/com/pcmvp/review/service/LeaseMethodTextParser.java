package com.pcmvp.review.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 租赁文本抽取的统一口径：A 维度 lease_method（是否公开招租）与
 * B 维度 lease_trade_method（交易方式，细则第四条枚举）互相独立，不互相推导。
 */
final class LeaseMethodTextParser {

    private static final String PUBLIC = "PUBLIC";
    private static final String NON_PUBLIC = "NON_PUBLIC";

    /** 方式词 → 枚举（长词优先，避免子串误命中）。 */
    private static final Map<String, String> TRADE_WORDS = new LinkedHashMap<>();

    static {
        TRADE_WORDS.put("公开招标", "OPEN_BIDDING");
        TRADE_WORDS.put("公开竞价", "AUCTION");
        TRADE_WORDS.put("竞价", "AUCTION");
        TRADE_WORDS.put("竞争性谈判", "COMPETITIVE_NEGOTIATION");
        TRADE_WORDS.put("单一来源谈判", "SINGLE_SOURCE_NEGOTIATION");
        TRADE_WORDS.put("单一来源", "SINGLE_SOURCE_NEGOTIATION");
        TRADE_WORDS.put("直接采用协议方式", "DIRECT_AGREEMENT");
        TRADE_WORDS.put("直接协议", "DIRECT_AGREEMENT");
        TRADE_WORDS.put("协议出租", "DIRECT_AGREEMENT");
        TRADE_WORDS.put("协议方式", "DIRECT_AGREEMENT");
        TRADE_WORDS.put("其他法定方式", "OTHER");
        TRADE_WORDS.put("其他方式", "OTHER");
    }

    private static final Pattern TRADE_WORD_PATTERN = buildWordPattern();
    private static final Pattern TRADE_LABEL_PATTERN = Pattern.compile(
            "(?:交易方式|出租方式|招租方式|承租人选择方式)\\s*(?:[:：]|为)\\s*([^\\n；;。]+)");
    private static final Pattern LEASE_LABEL_PATTERN = Pattern.compile(
            "(?:招租方式|是否公开招租)\\s*(?:[:：]|为)\\s*([^\\n；;。]+)");
    private static final Pattern ACTION_PATTERN = Pattern.compile(
            "拟采用|直接采用|确定采用|决定采用|采用|选用|选择|确定|通过|拟通过|以(?![下及来便此免上后前外内为])");
    private static final Pattern CITATION_PATTERN = Pattern.compile(
            "《[^》]*》|(?:根据|依据)[^。；;\\n]{0,30}第[一二三四五六七八九十百千0-9]+条|本细则|本办法|实施细则");
    private static final Pattern DECLARATION_PATTERN = Pattern.compile(
            "本次|本项目|该项目|拟采用|拟通过|确定采用|决定采用");
    private static final Pattern PUBLIC_RENT = Pattern.compile("(?<!非)公开招租");
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("[。；;\\n]");

    private LeaseMethodTextParser() {
    }

    /** A 维度：只识别明确表达的公开招租 / 非公开招租，冲突返回 null。 */
    static String extractLeaseMethod(String text) {
        if (text == null || text.isBlank()) return null;
        boolean pub = false;
        boolean non = false;

        Matcher label = LEASE_LABEL_PATTERN.matcher(text);
        while (label.find()) {
            String seg = label.group(1).trim();
            if (seg.contains("非公开")) {
                non = true;
            } else if (seg.contains("公开招租") || seg.equals("公开")) {
                pub = true;
            }
        }

        if (text.contains("非公开招租")) non = true;
        if (PUBLIC_RENT.matcher(text).find()) pub = true;

        // 招租语境中的独立「非公开」也算明确表达
        Matcher standalone = Pattern.compile("非公开").matcher(text);
        while (standalone.find()) {
            int from = text.lastIndexOf('\n', standalone.start()) + 1;
            int to = text.indexOf('\n', standalone.end());
            if (to < 0) to = text.length();
            String line = text.substring(from, to);
            if (line.contains("招租") || line.contains("出租") || line.contains("租赁")) {
                non = true;
                break;
            }
        }

        if (pub && non) return null;
        if (pub) return PUBLIC;
        if (non) return NON_PUBLIC;
        return null;
    }

    /** B 维度：细则第四条六值枚举；无法确定为单一方式时返回 null。 */
    static String extractTradeMethod(String text) {
        if (text == null || text.isBlank()) return null;

        // 1) 强标签优先
        Matcher label = TRADE_LABEL_PATTERN.matcher(text);
        while (label.find()) {
            Set<String> enums = enumsIn(label.group(1));
            if (enums.size() == 1) return enums.iterator().next();
            if (enums.size() > 1) return null;
        }

        // 引用法条且无本次采用声明的句子不作为申报事实
        String effective = removeCitedSentences(text);
        if (effective.isBlank()) return null;

        List<WordHit> hits = findHits(effective);

        // 2) 动作短语匹配：方式词前同一句存在采用语义
        Set<String> actionEnums = new LinkedHashSet<>();
        for (WordHit hit : hits) {
            if (ACTION_PATTERN.matcher(precedingSameSentence(effective, hit.start())).find()) {
                actionEnums.add(hit.enumValue());
            }
        }
        if (actionEnums.size() == 1) return actionEnums.iterator().next();
        if (actionEnums.size() > 1) return null;

        // 3) 裸词兜底：全文唯一方式词且无引用特征
        Set<String> bareEnums = new LinkedHashSet<>();
        for (WordHit hit : hits) bareEnums.add(hit.enumValue());
        if (bareEnums.size() == 1 && !CITATION_PATTERN.matcher(effective).find()) {
            return bareEnums.iterator().next();
        }
        return null;
    }

    private static Set<String> enumsIn(String segment) {
        Set<String> out = new LinkedHashSet<>();
        for (WordHit hit : findHits(segment)) out.add(hit.enumValue());
        return out;
    }

    private static List<WordHit> findHits(String text) {
        List<WordHit> hits = new ArrayList<>();
        Matcher matcher = TRADE_WORD_PATTERN.matcher(text);
        while (matcher.find()) {
            String value = TRADE_WORDS.get(matcher.group());
            if (value != null) hits.add(new WordHit(matcher.start(), matcher.end(), value));
        }
        return hits;
    }

    private static String precedingSameSentence(String text, int start) {
        String before = text.substring(Math.max(0, start - 20), start);
        int cut = -1;
        for (int i = before.length() - 1; i >= 0; i--) {
            char c = before.charAt(i);
            if (c == '。' || c == '；' || c == ';' || c == '\n') {
                cut = i;
                break;
            }
        }
        return cut >= 0 ? before.substring(cut + 1) : before;
    }

    private static String removeCitedSentences(String text) {
        List<String> kept = new ArrayList<>();
        for (String sentence : SENTENCE_SPLIT.split(text)) {
            if (sentence.isBlank()) continue;
            boolean cited = CITATION_PATTERN.matcher(sentence).find();
            boolean declared = DECLARATION_PATTERN.matcher(sentence).find();
            if (cited && !declared) continue;
            kept.add(sentence);
        }
        return String.join("。", kept);
    }

    private static Pattern buildWordPattern() {
        return Pattern.compile(TRADE_WORDS.keySet().stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .map(Pattern::quote)
                .collect(Collectors.joining("|")));
    }

    private record WordHit(int start, int end, String enumValue) {
    }
}
