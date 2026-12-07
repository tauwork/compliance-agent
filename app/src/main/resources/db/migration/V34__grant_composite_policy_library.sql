-- “综合政策”是 V32 新增的政策库，需要给已有权限的角色补授权；
-- 管理员在 SystemService 中会额外默认拥有全部政策库权限。
INSERT INTO sys_role_library (role_id, library_id)
SELECT DISTINCT rl.role_id, l.id
FROM sys_role_library rl
JOIN policy_library l ON l.name = '综合政策'
WHERE rl.library_id = (SELECT id FROM policy_library WHERE name = '未归类')
  AND NOT EXISTS (
    SELECT 1 FROM sys_role_library x
    WHERE x.role_id = rl.role_id AND x.library_id = l.id
  );
