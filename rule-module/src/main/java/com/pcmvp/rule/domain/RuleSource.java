package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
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
    /** 展示用：当前规则对应的条款项原文（非表字段，接口装配时按规则 itemId / 模型引用反查 clause_item）。 */
    @TableField(exist = false)
    private String itemText;
    /** 展示用：条款项在 quote 中的起始偏移（含），未定位到时为 null。 */
    @TableField(exist = false)
    private Integer itemStart;
    /** 展示用：条款项在 quote 中的结束偏移（不含），未定位到时为 null。 */
    @TableField(exist = false)
    private Integer itemEnd;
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
