-- 规则合并最小模型：不新增规则家族表，复用 rule 行。
-- merge_key 表示“同一义务”的语义键；同一 merge_key 下的多条规则是分支。
ALTER TABLE rule ADD COLUMN IF NOT EXISTS merge_key VARCHAR(256);
ALTER TABLE rule ADD COLUMN IF NOT EXISTS branch_no INT NOT NULL DEFAULT 1;
ALTER TABLE rule ADD COLUMN IF NOT EXISTS effective BOOLEAN NOT NULL DEFAULT true;
ALTER TABLE rule ADD COLUMN IF NOT EXISTS merged_into BIGINT;
ALTER TABLE rule ADD COLUMN IF NOT EXISTS tier VARCHAR(16);
ALTER TABLE rule ADD COLUMN IF NOT EXISTS owner_company_key VARCHAR(128);

CREATE INDEX IF NOT EXISTS idx_rule_merge_key ON rule (merge_key);
CREATE INDEX IF NOT EXISTS idx_rule_effective ON rule (effective);

-- 来源角色：PRIMARY=主依据，INCLUDED=纳入依据，REFERENCE=仅参照
ALTER TABLE rule_source ADD COLUMN IF NOT EXISTS source_role VARCHAR(16);
ALTER TABLE rule_source ADD COLUMN IF NOT EXISTS relation VARCHAR(16);

COMMENT ON COLUMN rule.merge_key IS '同一义务的语义键；同一键下多条规则为分支';
COMMENT ON COLUMN rule.effective IS '是否参与判定；被合并的规则置 false 并写 merged_into';
COMMENT ON COLUMN rule.tier IS 'PUBLIC=公共属性，COMPANY=公司制度';
COMMENT ON COLUMN rule.owner_company_key IS '公司制度的归属主体键；公共规则为空';
COMMENT ON COLUMN rule_source.source_role IS 'PRIMARY/INCLUDED/REFERENCE';
COMMENT ON COLUMN rule_source.relation IS 'SAME/STRICTER/LOOSER/INCOMPARABLE/REFERENCE';
