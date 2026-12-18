package com.pcmvp.rule.model;

import lombok.Getter;
import lombok.Setter;

/** 条款项只读摘录：规则出处展示时把整条原文收窄到对应条款项，避免 rule-module 依赖 policy-module。 */
@Getter
@Setter
public class ClauseItemExcerpt {

    private Long id;
    private Long clauseId;
    private String itemText;
    private Integer charStart;
    private Integer charEnd;
}
