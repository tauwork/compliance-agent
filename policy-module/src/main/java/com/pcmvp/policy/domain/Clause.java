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

    private String content;

    private String clauseType;  // duty/forbid/procedure/authorize

    private String revisedBy;   // ai/human

    /** 条款起点所在页：问答引用与规则草稿的溯源锚点，仅 pdf/ocr 来源有值 */
    private Integer pageNo;

    /** JSON 定位，见 DocLocator：kind/page/line/charStart/charEnd */
    private String locator;

    private LocalDateTime createdAt;
}
