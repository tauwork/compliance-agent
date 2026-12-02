package com.pcmvp.agent.retrieval;

import java.util.List;

/** 通道输入：调用方已按有效期与知识库权限圈定 policyIds。 */
public record SearchQuery(
        String question,
        List<Long> policyIds,
        List<String> terms
) {
}
