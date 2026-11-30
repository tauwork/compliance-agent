-- M4：对话助手历史会话（按用户隔离）。会话两级：conversation 归属用户，message 归属会话。
CREATE TABLE agent_conversation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL COMMENT '所属用户（sys_user.id）',
  title VARCHAR(64) NOT NULL DEFAULT '新对话' COMMENT '取首条提问前20字',
  message_count INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  KEY idx_user_time (user_id, deleted, updated_at),
  KEY idx_user_id (user_id, id)
) COMMENT '对话会话';

CREATE TABLE agent_message (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  conversation_id BIGINT NOT NULL,
  role VARCHAR(16) NOT NULL COMMENT 'user / assistant',
  content MEDIUMTEXT NOT NULL,
  sources TEXT COMMENT '依据条款 JSON 快照',
  mode VARCHAR(16) COMMENT 'deepseek / demo-fallback',
  latency_ms INT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_conv (conversation_id, id)
) COMMENT '对话消息';
