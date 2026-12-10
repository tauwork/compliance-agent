-- BUG-16：例外覆盖判定落地。
-- PERMISSION 项登记所属例外谓词（predicate_code）；例外谓词登记派生判定字段（derived_field）。
-- 覆盖层读取时按规则 DSL 是否引用该字段，对账"例外是否被规则引用"。
ALTER TABLE clause_item
  ADD COLUMN IF NOT EXISTS predicate_code VARCHAR(64);

ALTER TABLE rule_predicate
  ADD COLUMN IF NOT EXISTS derived_field VARCHAR(64);

UPDATE rule_predicate SET derived_field = 'nonpublic_lawfulness'
WHERE code = 'NONPUBLIC_LAWFUL' AND (derived_field IS NULL OR derived_field = '');

COMMENT ON COLUMN clause_item.predicate_code IS 'PERMISSION 项所属例外谓词代号（语义分析绑定，未绑定则为空）';
COMMENT ON COLUMN rule_predicate.derived_field IS '例外集合对应的派生判定字段，规则 DSL 引用该字段即视为引用该例外';
