package com.pcmvp.rule.service;

import java.util.List;
import java.util.Map;

/**
 * 审核待办的合并建议扩展点：rule-module 不依赖政策条款，由上层模块按条款标题补齐合并判断。
 * 实现方在每条待办 Map 上写入 merge 字段（可合并类型、关系、候选规则、同组草稿）。
 */
public interface ReviewMergeAdvisor {

    void annotate(List<Map<String, Object>> items);
}
