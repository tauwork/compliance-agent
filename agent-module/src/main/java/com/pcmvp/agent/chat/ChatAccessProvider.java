package com.pcmvp.agent.chat;

import java.util.List;

/**
 * 问答检索的知识库权限来源。
 * <p>agent-module 只定义接口，具体实现放在 app 模块（依赖 sys_user/sys_role/sys_role_library）。
 */
public interface ChatAccessProvider {

    /**
     * 返回可访问的知识库 ID。
     *
     * @return null 表示不限制（管理员）；空列表表示无任何权限（fail closed）
     */
    List<Long> allowedLibraryIds(Long userId);
}
