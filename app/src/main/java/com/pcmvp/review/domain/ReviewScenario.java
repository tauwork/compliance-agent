package com.pcmvp.review.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@TableName("review_scenario")
public class ReviewScenario {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    private String docType;

    /** 审核场景绑定的租赁条线：GOVERNMENT / COLLECTIVE */
    private String leaseSegment;

    private String remark;

    private LocalDateTime createdAt;
}
