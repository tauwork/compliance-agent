-- 用量看板：LLM 调用留痕补全 token / 用户 / 成功标记。
-- 历史行保持 NULL（未采集），不设默认值 0、不回填、不估算；0 表示真实采集到 0 token。
ALTER TABLE llm_call_log
  ADD COLUMN prompt_tokens INT NULL,
  ADD COLUMN completion_tokens INT NULL,
  ADD COLUMN total_tokens INT NULL,
  ADD COLUMN user_id BIGINT NULL,
  ADD COLUMN success SMALLINT NULL;
CREATE INDEX idx_llm_created_purpose ON llm_call_log (created_at, purpose);
CREATE INDEX idx_llm_user_created ON llm_call_log (user_id, created_at);
CREATE INDEX idx_llm_created_token ON llm_call_log (created_at, total_tokens);

-- 菜单授权：用量看板仅 admin / officer 可见，lease 不可见。
INSERT INTO sys_role_menu (role_id, menu_key)
SELECT r.id, '/usage' FROM sys_role r WHERE r.code IN ('admin', 'officer');
