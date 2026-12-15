package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 规则出处：规则 → 政策/条款/章节/页码/原文片段/生成方式。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule_source")
public class RuleSource {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long ruleId;
    private Long policyId;
    private String policyTitle;
    private Long clauseId;
    private String clauseKey;
    private String clauseNo;
    private String chapterPath;
    private String domain;
    private Integer pageNo;
    private Integer lineNo;
    private Integer charStart;
    private Integer charEnd;
    private String quote;
    /** 模型给出的原文依据片段（与 quote 不同：quote 是条款全文）。 */
    private String evidenceQuote;
    /** 依据片段是否命中所引条款；false 表示引用可能错位。 */
    private Boolean evidenceMatched;
    /** 命中时的人工核查提示（放宽型但书分档规则），判定视图命中行透出。 */
    private String checkHint;
    private Long sourceFileId;
    private String contentHash;
    private String generationMode;
    private String promptVersion;

    /** PRIMARY=主依据，INCLUDED=纳入依据，REFERENCE=仅参照。 */
    private String sourceRole;

    /** SAME/STRICTER/LOOSER/INCOMPARABLE/REFERENCE。 */
    private String relation;

    private LocalDateTime createdAt;
}
