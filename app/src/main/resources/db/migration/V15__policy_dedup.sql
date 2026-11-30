-- 政策入库去重：正文指纹 + 近似重复提示
-- 要点：
--   1) content_hash  = 归一化正文的 SHA-256，命中即硬拦（L1）
--   2) content_simhash = 归一化正文的 64 位 SimHash，用于近似重复提示（L2）
--   3) 两列都允许 NULL，启动时按需回填存量政策，旧代码可继续运行

ALTER TABLE policy
  ADD COLUMN content_hash CHAR(64) NULL,
  ADD COLUMN content_simhash BIGINT NULL;
CREATE INDEX idx_policy_content_hash ON policy (content_hash);
