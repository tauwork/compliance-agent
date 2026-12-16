package com.pcmvp.policy.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 子政策法规库，归属于一个分类。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("policy_library")
public class PolicyLibrary {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long categoryId;

    private String name;

    private String description;

    /** asset/guarantee/lease；自定义库为空 */
    private String scenario;

    /** 分组：ASSET / GUARANTEE / LEASE / OTHER */
    private String groupCode;

    /** 租赁条线：GOVERNMENT / COLLECTIVE；仅 LEASE 分组有值 */
    private String leaseSegment;

    private LocalDateTime createdAt;
}
