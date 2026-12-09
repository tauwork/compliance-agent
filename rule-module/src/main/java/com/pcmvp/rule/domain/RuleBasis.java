package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 一条规则的额外依据。判断标准不变，只增加条款。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule_basis")
public class RuleBasis {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long ruleId;
    private Long policyId;
    private Long clauseId;
    private Long itemId;
    private String clauseNo;
    private LocalDateTime createdAt;
}
