-- 工作台预审会话：消息区分普通问答与预审，payload 保存表单/预审结果 JSON 快照
ALTER TABLE agent_message ADD COLUMN IF NOT EXISTS kind VARCHAR(24);
ALTER TABLE agent_message ADD COLUMN IF NOT EXISTS payload TEXT;
UPDATE agent_message SET kind = 'chat' WHERE kind IS NULL;
ALTER TABLE agent_message ALTER COLUMN kind SET DEFAULT 'chat';
ALTER TABLE agent_message ALTER COLUMN kind SET NOT NULL;
