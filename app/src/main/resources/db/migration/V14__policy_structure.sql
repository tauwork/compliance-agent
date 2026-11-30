-- 政策库分片 B1a：统一结构层，clause 与 policy_chunk 双写
-- 设计依据：docs/政策库分片-B1a落地方案.md
-- 要点：
--   1) clause 增加稳定业务键、标题、章节路径、内容哈希、失效状态；不物理删除，只标 obsolete
--   2) policy_chunk 增加稳定分片键、归属条款、块类型、子片序号、人工修订标记
--   3) 所有新列先允许 NULL 或带默认值，旧代码可继续运行；回填完成后再按需收紧

ALTER TABLE clause
  ADD COLUMN clause_key VARCHAR(160),
  ADD COLUMN title VARCHAR(255),
  ADD COLUMN path VARCHAR(512),
  ADD COLUMN content_hash CHAR(64),
  ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'active';
ALTER TABLE clause ADD CONSTRAINT uk_policy_clause_key UNIQUE (policy_id, clause_key);
CREATE INDEX idx_clause_policy_status ON clause (policy_id, status);

ALTER TABLE policy_chunk
  ADD COLUMN chunk_key VARCHAR(160),
  ADD COLUMN clause_id BIGINT,
  ADD COLUMN unit_type VARCHAR(16) NOT NULL DEFAULT 'clause',
  ADD COLUMN part_no INT NOT NULL DEFAULT 1,
  ADD COLUMN path VARCHAR(512),
  ADD COLUMN revised_by VARCHAR(16) NOT NULL DEFAULT 'ai',
  ADD COLUMN content_hash CHAR(64);
ALTER TABLE policy_chunk ADD CONSTRAINT uk_policy_chunk_key UNIQUE (policy_id, chunk_key);
CREATE INDEX idx_chunk_clause ON policy_chunk (clause_id);
CREATE INDEX idx_chunk_policy_unit ON policy_chunk (policy_id, unit_type);
