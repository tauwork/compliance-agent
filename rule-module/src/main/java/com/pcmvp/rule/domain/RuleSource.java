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
    private Long sourceFileId;
    private String contentHash;
    private String generationMode;
    private String promptVersion;
    private LocalDateTime createdAt;
}
