-- 审计日志页面：默认只授予系统管理员，其他角色可在“角色权限”里自行勾选
INSERT INTO sys_role_menu (role_id, menu_key)
SELECT r.id, '/system/audit' FROM sys_role r WHERE r.code = 'admin';
