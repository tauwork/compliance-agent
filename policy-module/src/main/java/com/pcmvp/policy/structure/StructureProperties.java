package com.pcmvp.policy.structure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 结构层开关。默认关闭：部署时只加表，行为与旧实现完全一致；验证通过后再打开。
 * <p>环境变量：STRUCTURE_V2_ENABLED=true。
 */
@Component
@ConfigurationProperties(prefix = "app.structure.v2")
public class StructureProperties {

    private boolean enabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
