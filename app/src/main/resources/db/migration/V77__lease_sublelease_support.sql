-- 转租、分租合法例外的证明材料事实（跨文档通用，不枚举具体情形）
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS sublease_support VARCHAR(16);

-- 字段登记存档（权威字典仍是 field-guide.yml）
INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease', 'sublease_support', '转租分租例外证明', 'enum', NULL, '["COMPLETE","MISSING"]',
  '["转租分租例外证明","转租、分租例外证明","同意转租证明材料"]', 'subleaseSupport', 'form', false)
ON CONFLICT (scenario, name) DO NOTHING;
