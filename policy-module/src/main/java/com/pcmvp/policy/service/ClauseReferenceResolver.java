package com.pcmvp.policy.service;

import com.pcmvp.policy.domain.Clause;
import com.pcmvp.policy.structure.semantic.SemanticLexiconRegistry;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

/**
 * 条款内引用解析：把「本指引第十六条」「按照第二十二条」解析到同一政策内的被引条款。
 *
 * <p>模式来自 semantic-roles.yml 的 clauseReference 配置，是通用公文用语模式，
 * 不绑定任何政策或条号。生成侧用解析结果把被引条款原文注入 prompt 并放宽 evidence 接地范围；
 * 归因侧用同一解析结果区分「引用可解析」与「悬空引用」，
 * 保证引用的发现、接地校验和未生成归因使用同一份确定性真值。
 *
 * <p>边界：只解析条级引用（第X条）；「本款第（二）项」这类款内项引用不在此列，
 * 它们发生在同一批条款项内，模型天然可见。相对引用（前款/上述规定）无条号，不可解析，
 * 归因上按其他原因处理，不误标引用。
 */
@Service
public class ClauseReferenceResolver {

    /** 一处引用的解析结果：target 为 null 表示悬空引用（条号在本文档中不存在）。 */
    public record ClauseRefResolution(String raw, String targetNo, Clause target) {
    }

    private final SemanticLexiconRegistry lexiconRegistry;

    public ClauseReferenceResolver(SemanticLexiconRegistry lexiconRegistry) {
        this.lexiconRegistry = lexiconRegistry;
    }

    /**
     * 解析 item 文本中的全部条款内引用，同一目标条号只保留一处。
     *
     * @param itemText 当前条款项原文
     * @param clauses  同一政策下的全部条款
     * @return 按出现顺序的解析结果；悬空引用也返回（target=null），供归因区分
     */
    public List<ClauseRefResolution> resolve(String itemText, List<Clause> clauses) {
        List<ClauseRefResolution> out = new ArrayList<>();
        if (itemText == null || itemText.isBlank() || clauses == null || clauses.isEmpty()) {
            return out;
        }
        // 与归因侧 classifyByText 的 compact 口径一致：先去空白再匹配，条号中间的空格（第 15 条）也能解析
        String t = itemText.replaceAll("\\s+", "");
        Map<String, Clause> byNo = new LinkedHashMap<>();
        for (Clause c : clauses) {
            String no = normalizeRef(c.getClauseNo());
            if (!no.isEmpty()) {
                byNo.putIfAbsent(no, c);
            }
        }
        var reference = lexiconRegistry.lexicon().getClauseReference();
        Map<String, ClauseRefResolution> seen = new LinkedHashMap<>();
        Matcher m = reference.full().matcher(t);
        while (m.find()) {
            Matcher nm = reference.no().matcher(m.group());
            if (!nm.find()) {
                continue;
            }
            String targetNo = normalizeRef(nm.group());
            if (targetNo.isEmpty() || seen.containsKey(targetNo)) {
                continue;
            }
            ClauseRefResolution r = new ClauseRefResolution(m.group(), targetNo, byNo.get(targetNo));
            seen.put(targetNo, r);
            out.add(r);
        }
        return out;
    }

    /** 条号归一：去空白、去尾部标点，与拆解侧 resolveClause 的归一口径一致。 */
    static String normalizeRef(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("\\s+", "").replaceAll("[、.．:：]+$", "");
    }
}
