package com.pcmvp.policy.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 政策条款 */
@Getter
@Setter
@NoArgsConstructor
@TableName("clause")
public class Clause {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long policyId;

    private String clauseNo;

    /** 稳定业务键：policyId:normalizedClauseNo:occurrence，重复条号靠 occurrence 区分 */
    private String clauseKey;

    /** 条标题，如“豁免情形” */
    private String title;

    private String content;

    /** 章节路径，如“第一章 总则 > 第一节 一般规定” */
    private String path;

    /** 条款内容 SHA-256，用于判断原文是否变化 */
    private String contentHash;

    /** active/obsolete：新结构里消失的条款只标失效，不物理删除 */
    private String status;

    private String clauseType;  // duty/forbid/procedure/authorize

    /** 条款业务域：lease/asset/guarantee/general；综合政策按域分别生成规则 */
    private String domain;

    private String revisedBy;   // ai/human

    /** 条款起点所在页：问答引用与规则草稿的溯源锚点，仅 pdf/ocr 来源有值 */
    private Integer pageNo;

    /** JSON 定位，见 DocLocator：kind/page/line/charStart/charEnd */
    private String locator;

    private LocalDateTime createdAt;
}
