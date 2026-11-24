-- 大模型接入配置：界面可维护，替代改环境变量重启
CREATE TABLE sys_model_provider (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(64) NOT NULL COMMENT '显示名，如 DeepSeek 主力模型',
  provider VARCHAR(32) NOT NULL DEFAULT 'openai-compatible' COMMENT '协议类型，暂只支持 OpenAI 兼容',
  base_url VARCHAR(255) NOT NULL COMMENT '完整地址，含 /v1，如 https://api.deepseek.com/v1',
  api_key VARCHAR(1024) COMMENT 'AES-GCM 密文，格式 v1:base64iv:base64data',
  chat_model VARCHAR(128) NOT NULL COMMENT '对话模型，如 deepseek-chat',
  reasoner_model VARCHAR(128) COMMENT '推理模型，可空',
  timeout_seconds INT NOT NULL DEFAULT 60,
  enabled TINYINT NOT NULL DEFAULT 1,
  is_default TINYINT NOT NULL DEFAULT 0,
  remark VARCHAR(255),
  last_test_at DATETIME,
  last_test_ok TINYINT,
  last_test_ms INT,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  KEY idx_default (is_default, enabled)
) COMMENT '大模型接入配置';

-- 菜单授权：模型配置只给系统管理员
INSERT INTO sys_role_menu (role_id, menu_key)
SELECT r.id, '/system/models' FROM sys_role r WHERE r.code = 'admin';

-- 初始一条 DeepSeek，密钥留空由界面填写
INSERT INTO sys_model_provider
  (name, provider, base_url, api_key, chat_model, reasoner_model, enabled, is_default, remark)
VALUES
  ('DeepSeek 主力模型', 'openai-compatible', 'https://api.deepseek.com/v1', NULL,
   'deepseek-chat', 'deepseek-reasoner', 1, 1, '官方 OpenAI 兼容接口');
