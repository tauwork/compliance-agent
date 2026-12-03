package com.pcmvp.app.eval;

import com.pcmvp.audit.service.HashChainService;
import com.pcmvp.policy.eval.EvalAuditHook;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * {@link EvalAuditHook} 的审计侧实现。
 *
 * <p>为什么这条适配必须放在 app 模块：{@code audit-module} 的 pom 里已经依赖
 * {@code policy-module}（audit 要读 policy 的实体），所以 {@code policy-module}
 * 反向引用 {@code HashChainService} 会构成循环依赖，Maven 会直接拒绝构建。
 * app 同时依赖两者，是唯一的装配点。
 *
 * <p>事务语义：{@code EvalRunService.finishRun()} 是 {@code @Transactional}，
 * 本方法随调用链加入同一个事务（{@code HashChainService.append} 也是 REQUIRED），
 * 因此"run 终态"和"审计落链"要么一起提交，要么一起回滚。
 * <b>不要给这个方法或 append 加 REQUIRES_NEW</b>——那会把原子性拆掉，
 * 出现"run 已完成但链上没有记录"，或者反过来。
 */
@Component
public class EvalAuditHookImpl implements EvalAuditHook {

    /** 审计日志的业务类型标识（audit_log.biz_type）。 */
    public static final String BIZ_TYPE = "EVAL";

    private final HashChainService chain;

    public EvalAuditHookImpl(HashChainService chain) {
        this.chain = chain;
    }

    @Override
    public void append(String eventId, String action, String entityRef, Map<String, Object> payload) {
        chain.append(eventId, BIZ_TYPE, action, entityRef, payload);
    }
}
