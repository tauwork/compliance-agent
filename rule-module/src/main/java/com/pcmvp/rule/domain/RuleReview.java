package com.pcmvp.rule.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 规则审核待办。一次决定一张卡，处理结果留下来，下次拆解不再问。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("rule_review")
public class RuleReview {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String fingerprint;
    private String decisionType;
    private String status;
    private String resolution;
    private String scenario;
    private String scopeLabel;
    private Long policyId;
    private Long publishedRuleId;
    private Long draftRuleId;
    private Long otherRuleId;
    private Long itemId;
    private Long otherItemId;
    private Long clauseId;
    private String clauseNo;
    private String itemText;
    private String proposedDsl;
    private String proposedName;
    private Boolean proposedReviewRequired;
    private String detail;
    /** update 待办携带的人工核查提示，replace 时写入 rule_source.check_hint。 */
    private String checkHint;
    private LocalDateTime createdAt;
    private LocalDateTime resolvedAt;
}
