package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 许可例外谓词。已有代号不覆盖，只补配置里写出的新分支。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule_predicate")
public class RulePredicate {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long policyId;

    private String code;

    private String name;

    private String articleNo;

    private String valueType;

    /** 例外集合对应的派生判定字段，规则 DSL 引用该字段即视为引用该例外。 */
    private String derivedField;

    private String branches;

    /** 谓词仅在 appliesField 的事实取值等于 appliesValue 时才派生。 */
    private String appliesField;

    private String appliesValue;

    private Boolean enabled;

    private LocalDateTime createdAt;
}
