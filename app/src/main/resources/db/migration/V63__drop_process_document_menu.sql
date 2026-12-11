-- 临时单据入口下线。角色上残留的菜单权限一并去掉。
DELETE FROM sys_role_menu WHERE menu_key = '/documents/process';
