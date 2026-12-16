package com.pcmvp.audit.review;

/** 由审核场景配置决定规则集和知识库。没有实现时按业务类型走全部已发布规则。 */
public interface ReviewScopeResolver {

    /**
     * @param leaseSegment 租赁条线；只匹配同条线的审核场景，避免同一张单据命中两个场景
     */
    ReviewScope resolve(String businessScenario, String leaseSegment);
}
