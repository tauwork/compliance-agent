package com.pcmvp.policy.structure.parser.persist;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 一次 shadow 解析运行。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("document_parse_run")
public class DocumentParseRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long policyId;

    private String parserVersion;

    private String profileCode;

    private Integer clauseCount;

    private Integer nodeCount;

    private Integer edgeCount;

    private Integer fragmentNodes;

    private Integer emptyNodes;

    private Integer numberingErrors;

    private LocalDateTime createdAt;
}
