package com.pcmvp.app.security;

import com.pcmvp.policy.security.PolicyAdminGuard;
import com.pcmvp.system.service.SystemService;
import org.springframework.stereotype.Component;

/** 政策删除的管理员口径：与系统用户/角色保持一致。 */
@Component
public class AppPolicyAdminGuard implements PolicyAdminGuard {

    private final SystemService systemService;

    public AppPolicyAdminGuard(SystemService systemService) {
        this.systemService = systemService;
    }

    @Override
    public boolean isAdmin(Long userId) {
        return systemService.isAdminUser(userId);
    }
}
