package com.pcmvp.policy.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 政策文档分片：按条款或段落切开，可改、可删。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("policy_chunk")
public class PolicyChunk {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long policyId;

    private Integer seq;

    /** 稳定分片键：条款片为 clauseKey:pN，非条款块为 unitType:order */
    private String chunkKey;

    /** 所属条款；章节/前言/无条款段落为空 */
    private Long clauseId;

    /** clause/chapter/section/table/preamble/paragraph */
    private String unitType;

    /** 长条款子片序号，从 1 开始 */
    private Integer partNo;

    private String heading;

    private String content;

    /** 词面索引专用文本：jieba 全模式分词、去标点停用词后空格拼接；只召回不打分。 */
    private String searchText;

    private Integer charCount;

    /** 章节路径，如“第一章 总则 > 第一节 一般规定” */
    private String path;

    /** ai/human：人工修订的分片在重建时保留内容 */
    private String revisedBy;

    /** 分片内容 SHA-256 */
    private String contentHash;

    private Boolean enabled;

    /** 分片起点所在页，仅 pdf/ocr 来源有值 */
    private Integer pageNo;

    /** JSON 定位，见 DocLocator：kind/page/line/charStart/charEnd */
    private String locator;

    private LocalDateTime createdAt;
}
