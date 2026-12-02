-- B 阶段检索层：模型配置按类型隔离（LLM / EMBEDDING / RERANKER）。
-- 设计依据：docs/检索层-POC方案.md 第 5 节。

ALTER TABLE sys_model_provider
  ADD COLUMN model_type VARCHAR(16) NOT NULL DEFAULT 'LLM',
  ADD COLUMN model_name VARCHAR(128),
  ADD COLUMN dim SMALLINT,
  ADD COLUMN max_tokens INT;

-- 已有配置全部是对话模型
UPDATE sys_model_provider SET model_type = 'LLM' WHERE model_type IS NULL OR model_type = '';

-- 同一类型只允许一个启用中的默认项。
-- 注意：setDefault 必须先按 model_type 清空，否则会清掉别的类型的默认。
CREATE UNIQUE INDEX uk_provider_default_per_type
  ON sys_model_provider (model_type) WHERE is_default AND enabled;

CREATE INDEX idx_model_provider_type ON sys_model_provider (model_type, enabled);

-- 本地 TEI 默认模型：模型文件由 compose 的 volume 挂载，不依赖运行时联网。
-- base_url 使用 compose 服务名；单机非容器运行时可在页面改成本机地址。
INSERT INTO sys_model_provider
  (name, provider, base_url, api_key, chat_model, reasoner_model, enabled, is_default,
   remark, model_type, model_name, dim, max_tokens)
SELECT '本地向量模型 bge-large-zh-v1.5', 'tei', 'http://embed:80', NULL,
       'BAAI/bge-large-zh-v1.5', NULL, TRUE, TRUE,
       'TEI /embed，1024 维，query 侧自动加检索指令前缀', 'EMBEDDING',
       'BAAI/bge-large-zh-v1.5', 1024, 512
WHERE NOT EXISTS (SELECT 1 FROM sys_model_provider WHERE model_type = 'EMBEDDING');

INSERT INTO sys_model_provider
  (name, provider, base_url, api_key, chat_model, reasoner_model, enabled, is_default,
   remark, model_type, model_name, dim, max_tokens)
SELECT '本地重排模型 bge-reranker-v2-m3', 'tei', 'http://rerank:80', NULL,
       'BAAI/bge-reranker-v2-m3', NULL, TRUE, TRUE,
       'TEI /rerank，候选 Top10–20', 'RERANKER',
       'BAAI/bge-reranker-v2-m3', NULL, NULL
WHERE NOT EXISTS (SELECT 1 FROM sys_model_provider WHERE model_type = 'RERANKER');
