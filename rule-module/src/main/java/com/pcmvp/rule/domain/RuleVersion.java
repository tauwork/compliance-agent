package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 不可变规则版本。执行时优先读 active 行，没有则回退 rule.dsl。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule_version")
public class RuleVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long ruleId;

    private Integer versionNo;

    private String dsl;

    private Boolean reviewRequired;

    private LocalDateTime effectiveFrom;

    private LocalDateTime effectiveTo;

    private String status;

    private Long supersedesId;

    private LocalDateTime createdAt;
}
