package com.pcmvp.policy.eval;

import java.util.Map;

/**
 * run 审计挂钩（策略层出事件，审计装配在 app 模块）。
 *
 * <p><b>为什么是接口而不是直接注入 HashChainService</b>：
 * 依赖方向是 {@code audit-module → policy-module}（audit 模块的 pom 里有 policy-module），
 * 所以 policy-module 反向引用 audit-module 就是**循环依赖**，Maven 直接拒绝。
 * 这里留一个只有两个方法的接口，{@code app} 模块用 HashChainService 实现它。
 *
 * <p>调用发生在 {@code EvalRunService.finishRun()} 的同一个事务里（实现侧不得加
 * REQUIRES_NEW），保证"run 终态"与"审计落链"原子提交：只要有一边失败，整笔回滚，
 * 不会出现"run 已完成但链上没有记录"或者"链上有记录但 run 回滚了"。
 */
public interface EvalAuditHook {

    /**
     * @param eventId   全局唯一事件 id
     * @param action    形如 {@code run.completed} / {@code run.failed}
     * @param entityRef 形如 {@code eval_run:123}
     * @param payload   已裁剪的载荷（指纹全放、结论只放聚合、明细只放摘要）
     */
    void append(String eventId, String action, String entityRef, Map<String, Object> payload);
}
