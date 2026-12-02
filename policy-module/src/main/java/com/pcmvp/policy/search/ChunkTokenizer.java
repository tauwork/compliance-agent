package com.pcmvp.policy.search;

import com.huaban.analysis.jieba.JiebaSegmenter;
import com.huaban.analysis.jieba.SegToken;
import com.huaban.analysis.jieba.WordDictionary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 词面索引分词器：jieba 全模式（INDEX），过滤标点、空白与高频停用词。
 * <p>search_text 只负责召回，不参与打分；打分仍用原始 content。
 * <p>Jieba 词典随 jar 内置，不依赖运行时联网。分词异常时退回 2-gram，保证索引不中断。
 */
@Component
public class ChunkTokenizer {

    private static final Logger log = LoggerFactory.getLogger(ChunkTokenizer.class);

    private static final JiebaSegmenter SEGMENTER = new JiebaSegmenter();

    /** 单测/无 Spring 环境使用；不加载用户词典。 */
    public ChunkTokenizer() {
    }

    /** 词典只在启动时加载一次；变更后需全量重建 search_text。 */
    @Autowired
    public ChunkTokenizer(SearchProperties props) {
        String dict = props.getUserDict();
        if (dict != null && !dict.isBlank()) {
            Path path = Path.of(dict.trim());
            if (Files.isRegularFile(path)) {
                try {
                    WordDictionary.getInstance().loadUserDict(path, StandardCharsets.UTF_8);
                    log.info("jieba user dict loaded: {}", path);
                } catch (RuntimeException e) {
                    log.warn("jieba user dict load failed path={}: {}", path, e.getMessage());
                }
            } else {
                log.warn("jieba user dict not found: {}", path);
            }
        }
    }

    private static final Set<String> STOPWORDS = Set.of(
            "的", "了", "和", "与", "及", "或", "在", "对", "为", "是", "有", "不", "等",
            "中", "按", "本", "该", "其", "应", "可", "由", "向", "将", "把", "被", "从",
            "到", "就", "都", "也", "还", "而", "但", "并", "且", "如", "若", "则", "以",
            "之", "于", "上", "下", "内", "外", "前", "后", "时", "日", "年", "月",
            "根据", "关于", "对于", "以及", "一个", "进行", "相关", "有关", "需要", "可以",
            "其中", "其他", "本省", "本市"
    );

    private static final int MAX_TERMS = 512;
    private static final int MAX_QUERY_TERMS = 32;

    /** 词面索引文本：heading + 条款号 + 正文，按 token 去重后空格拼接。 */
    public String buildSearchText(String heading, String clauseNo, String content) {
        StringBuilder raw = new StringBuilder();
        append(raw, heading);
        append(raw, clauseNo);
        append(raw, content);
        return String.join(" ", terms(raw.toString(), MAX_TERMS));
    }

    /** 检索词：与索引同一套分词/过滤规则，只取前 N 个，避免 tsquery 过长。 */
    public List<String> queryTerms(String question) {
        return terms(question, MAX_QUERY_TERMS);
    }

    public List<String> terms(String text, int limit) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        try {
            for (SegToken token : SEGMENTER.process(text, JiebaSegmenter.SegMode.INDEX)) {
                String word = normalize(token.word);
                if (keep(word)) {
                    out.add(word);
                }
                if (out.size() >= limit) {
                    break;
                }
            }
        } catch (RuntimeException e) {
            // 词典/分词异常不能把整条写入链路拖死：退回 2-gram
            out.clear();
            fallbackBigrams(text, out, limit);
        }
        if (out.isEmpty()) {
            fallbackBigrams(text, out, limit);
        }
        return new ArrayList<>(out);
    }

    private static void fallbackBigrams(String text, Set<String> out, int limit) {
        String clean = text.replaceAll("[\\p{P}\\p{S}\\s]+", "");
        for (int i = 0; i + 2 <= clean.length() && out.size() < limit; i++) {
            String g = clean.substring(i, i + 2);
            if (keep(g)) {
                out.add(g);
            }
        }
    }

    private static String normalize(String word) {
        if (word == null) return "";
        return word.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean keep(String word) {
        if (word == null || word.isBlank()) return false;
        if (STOPWORDS.contains(word)) return false;
        // 纯标点/符号/空白丢弃；单个汉字也丢弃（中文全模式里噪声太多）
        if (word.codePoints().allMatch(cp -> !Character.isLetterOrDigit(cp))) return false;
        if (word.length() == 1 && Character.UnicodeScript.of(word.codePointAt(0))
                == Character.UnicodeScript.HAN) {
            return false;
        }
        return true;
    }

    private static void append(StringBuilder sb, String s) {
        if (s == null || s.isBlank()) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(s);
    }
}
