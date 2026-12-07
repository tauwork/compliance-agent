package com.pcmvp.policy.security;

/**
 * 政策管理员校验出口。
 * <p>接口放在 policy-module、由 app 模块用系统用户/角色实现，
 * 避免 policy-module 反向依赖 app 模块成环。删除政策是破坏性操作，只允许管理员执行。
 */
public interface PolicyAdminGuard {

    boolean isAdmin(Long userId);
}
