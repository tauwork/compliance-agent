package com.pcmvp.app.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pcmvp.agent.chat.ChatAccessProvider;
import com.pcmvp.system.domain.SysRole;
import com.pcmvp.system.domain.SysRoleLibrary;
import com.pcmvp.system.domain.SysUser;
import com.pcmvp.system.mapper.SysRoleLibraryMapper;
import com.pcmvp.system.mapper.SysRoleMapper;
import com.pcmvp.system.mapper.SysUserMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * 问答知识库权限：管理员不限制，其它角色按 sys_role_library 授权。
 * <p>用户/角色缺失、账号禁用、未授权均 fail closed（返回空列表）。
 */
@Service
public class ChatAccessProviderImpl implements ChatAccessProvider {

    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysRoleLibraryMapper roleLibraryMapper;

    public ChatAccessProviderImpl(SysUserMapper userMapper, SysRoleMapper roleMapper,
                                  SysRoleLibraryMapper roleLibraryMapper) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.roleLibraryMapper = roleLibraryMapper;
    }

    @Override
    public List<Long> allowedLibraryIds(Long userId) {
        if (userId == null) {
            return List.of();
        }
        SysUser user = userMapper.selectById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            return List.of();
        }
        SysRole role = roleMapper.selectById(user.getRoleId());
        if (role == null) {
            return List.of();
        }
        if ("admin".equals(role.getCode())) {
            // 语义是“不限制”，新建子库后管理员无需额外授权即可见
            return null;
        }
        List<SysRoleLibrary> rows = roleLibraryMapper.selectList(
                new LambdaQueryWrapper<SysRoleLibrary>().eq(SysRoleLibrary::getRoleId, role.getId()));
        if (rows == null) {
            return List.of();
        }
        return rows.stream()
                .filter(Objects::nonNull)
                .map(SysRoleLibrary::getLibraryId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }
}
