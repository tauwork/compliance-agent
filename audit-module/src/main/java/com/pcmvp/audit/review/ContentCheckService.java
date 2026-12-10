package com.pcmvp.audit.review;

import com.pcmvp.rule.domain.Rule;

import java.util.List;
import java.util.Map;

/**
 * 内容核查：规则只记录「某份文件应当写明某项内容」，这里阅读文件判断有没有写到。
 * <p>只有读到文件、并确认其中没有这项内容时才算未写明；文件没提供、读不出来或判断不了，一律算无法判断。
 */
public interface ContentCheckService {

    String FOUND = "FOUND";
    String MISSING = "MISSING";
    String UNKNOWN = "UNKNOWN";

    /**
     * 逐条核查内容规则。
     *
     * @param rules     rule_kind 为 CONTENT 的规则
     * @param documents 本次提交的文件及其可读文本
     * @return 规则编码到核查结果的对应关系；没有返回结果的规则按无法判断处理
     */
    Map<String, Check> check(List<Rule> rules, List<SourceDocument> documents);

    /** 一份提交的文件：name 是文件名，text 是可读文本。 */
    record SourceDocument(String name, String text) {
    }

    /**
     * 核查结果。
     *
     * @param status FOUND（已写明）、MISSING（确认未写明）、UNKNOWN（无法判断）
     * @param quote  已写明时，文件中能证明它的原文
     * @param note   给人看的原因，尤其是无法判断的原因
     */
    record Check(String status, String quote, String note) {
    }
}
