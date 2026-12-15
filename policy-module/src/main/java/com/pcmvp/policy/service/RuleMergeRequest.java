package com.pcmvp.policy.service;

import java.util.List;

/** 分项合并请求：只执行用户选中的公共分支/公司规则。 */
public record RuleMergeRequest(String scenario, Boolean dryRun, List<Selection> selections) {

    public record Selection(String type, String mergeKey, String branchKey, Long ruleId) {
    }
}
