-- 租赁交易方式合法例外的证明材料事实（跨文档通用，不枚举具体情形）
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS single_source_support VARCHAR(16);
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS direct_agreement_support VARCHAR(16);

-- 例外谓词适用方式元数据（通用：谓词在哪个字段取哪个值时才派生）
ALTER TABLE rule_predicate
  ADD COLUMN IF NOT EXISTS applies_field VARCHAR(64);
ALTER TABLE rule_predicate
  ADD COLUMN IF NOT EXISTS applies_value VARCHAR(64);

-- 字段登记存档（权威字典仍是 field-guide.yml）
INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease', 'single_source_support', '单一来源例外证明', 'enum', NULL, '["COMPLETE","MISSING"]',
  '["单一来源情形证明材料","单一来源适用情形证明"]', 'singleSourceSupport', 'form', false),
 ('lease', 'direct_agreement_support', '直接协议例外证明', 'enum', NULL, '["COMPLETE","MISSING"]',
  '["直接协议适用情形证明","协议租赁适用情形证明"]', 'directAgreementSupport', 'form', false),
 ('lease', 'single_source_lawfulness', '单一来源合法性', 'enum', NULL, '["LAWFUL","UNLAWFUL","UNVERIFIED"]',
  NULL, NULL, 'derived', false),
 ('lease', 'direct_agreement_lawfulness', '直接协议合法性', 'enum', NULL, '["LAWFUL","UNLAWFUL","UNVERIFIED"]',
  NULL, NULL, 'derived', false)
ON CONFLICT (scenario, name) DO NOTHING;

-- bidder_count 复用为「符合条件的意向承租人数量」，统一展示与抽取标签口径
INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease', 'bidder_count', '符合条件的意向承租人数量', 'number', NULL, NULL,
  '["报名人数","意向承租人数","意向承租方数量","符合条件的意向承租人数量"]', 'bidderCount', 'form', false)
ON CONFLICT (scenario, name) DO NOTHING;

UPDATE rule_field
   SET label = '符合条件的意向承租人数量',
       extract_labels = '["报名人数","意向承租人数","意向承租方数量","符合条件的意向承租人数量"]'
 WHERE scenario = 'lease' AND name = 'bidder_count';
