-- 政策库分片 B1a：统一结构层，clause 与 policy_chunk 双写
-- 设计依据：docs/政策库分片-B1a落地方案.md
-- 要点：
--   1) clause 增加稳定业务键、标题、章节路径、内容哈希、失效状态；不物理删除，只标 obsolete
--   2) policy_chunk 增加稳定分片键、归属条款、块类型、子片序号、人工修订标记
--   3) 所有新列先允许 NULL 或带默认值，旧代码可继续运行；回填完成后再按需收紧

ALTER TABLE clause
  ADD COLUMN clause_key VARCHAR(160) NULL COMMENT 'policyId:normalizedClauseNo:occurrence',
  ADD COLUMN title VARCHAR(255) NULL COMMENT '条标题，如“豁免情形”',
  ADD COLUMN path VARCHAR(512) NULL COMMENT '第一章 总则 > 第一节 一般规定',
  ADD COLUMN content_hash CHAR(64) NULL,
  ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'active' COMMENT 'active/obsolete',
  ADD UNIQUE KEY uk_policy_clause_key (policy_id, clause_key),
  ADD KEY idx_policy_status (policy_id, status);

ALTER TABLE policy_chunk
  ADD COLUMN chunk_key VARCHAR(160) NULL COMMENT 'clauseKey:pN 或 unitType:order',
  ADD COLUMN clause_id BIGINT NULL COMMENT '所属条款；非条款块为空',
  ADD COLUMN unit_type VARCHAR(16) NOT NULL DEFAULT 'clause'
    COMMENT 'clause/chapter/section/table/preamble/paragraph',
  ADD COLUMN part_no INT NOT NULL DEFAULT 1 COMMENT '长条款子片序号，从 1 开始',
  ADD COLUMN path VARCHAR(512) NULL,
  ADD COLUMN revised_by VARCHAR(16) NOT NULL DEFAULT 'ai' COMMENT 'ai/human',
  ADD COLUMN content_hash CHAR(64) NULL,
  ADD UNIQUE KEY uk_policy_chunk_key (policy_id, chunk_key),
  ADD KEY idx_clause (clause_id),
  ADD KEY idx_policy_unit (policy_id, unit_type);
