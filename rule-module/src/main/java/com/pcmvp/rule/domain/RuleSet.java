package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 规则集，归属于一个分类。scenario 只标记内置三资集合，供新草稿归集。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule_set")
public class RuleSet {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long categoryId;

    private String name;

    private String description;

    private String scenario;

    /** 分组：ASSET / GUARANTEE / LEASE / OTHER */
    private String groupCode;

    /** 租赁条线：GOVERNMENT / COLLECTIVE；仅 LEASE 分组有值，未归集为空 */
    private String leaseSegment;

    private LocalDateTime createdAt;
}
