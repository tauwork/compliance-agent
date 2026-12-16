package com.pcmvp.audit.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** 前置预审意见单：result=PASS/RED/YELLOW，hits=命中规则JSON数组 */
@Getter
@Setter
@NoArgsConstructor
@TableName("precheck_opinion")
public class PrecheckOpinion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long declarationId;

    /** 场景隔离：asset/guarantee/lease。三张申报表 id 会撞号，必须和 declarationId 一起查。 */
    private String scenario;

    private String result;   // PASS/RED/YELLOW

    private String hits;     // JSON: [{code,name,severity,clauseRef,advice,quote,status}]

    /** 判定当时的事实快照。巡检重放这份快照。 */
    private String factSnapshot;

    /** 本次意见适用的政策 id，逗号分隔。没有则空。 */
    private String policyIds;

    /** 本次命中所读到的 rule_version id，逗号分隔。没有 active 版本时为空。 */
    private String ruleVersionIds;

    /** rule_version 或 rule-dsl-fallback。 */
    private String ruleSetVersion;

    /** 判定当时的租赁条线快照：GOVERNMENT / COLLECTIVE，非租赁为空 */
    private String leaseSegment;

    private LocalDateTime createdAt;
}
