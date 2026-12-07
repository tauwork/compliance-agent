package com.pcmvp.audit.review;

/** 由审核场景配置决定规则集和知识库。没有实现时按业务类型走全部已发布规则。 */
public interface ReviewScopeResolver {

    ReviewScope resolve(String businessScenario);
}
