-- 用量看板：LLM 调用留痕补全 token / 用户 / 成功标记。
-- 历史行保持 NULL（未采集），不设默认值 0、不回填、不估算；0 表示真实采集到 0 token。
ALTER TABLE llm_call_log
  ADD COLUMN prompt_tokens INT NULL COMMENT '输入token，NULL=改造前未采集',
  ADD COLUMN completion_tokens INT NULL COMMENT '输出token，NULL=改造前未采集',
  ADD COLUMN total_tokens INT NULL COMMENT '合计token，NULL=改造前未采集',
  ADD COLUMN user_id BIGINT NULL COMMENT '发起调用的用户ID，NULL=改造前未采集',
  ADD COLUMN success TINYINT NULL COMMENT '1成功 0失败 NULL=未记录',
  ADD KEY idx_created_purpose (created_at, purpose),
  ADD KEY idx_user_created (user_id, created_at),
  ADD KEY idx_created_token (created_at, total_tokens);

-- 菜单授权：用量看板仅 admin / officer 可见，lease 不可见。
INSERT INTO sys_role_menu (role_id, menu_key)
SELECT r.id, '/usage' FROM sys_role r WHERE r.code IN ('admin', 'officer');
