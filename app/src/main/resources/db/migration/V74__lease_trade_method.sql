-- 租赁交易方式（细则第四条枚举），与 lease_method（是否公开招租）为两个独立维度
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS lease_trade_method VARCHAR(32);

-- 字段登记存档（权威字典是 field-guide.yml，此处仅按惯例登记）
INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES ('lease', 'lease_trade_method', '交易方式', 'enum', NULL,
  '["OPEN_BIDDING","AUCTION","COMPETITIVE_NEGOTIATION","SINGLE_SOURCE_NEGOTIATION","DIRECT_AGREEMENT","OTHER"]',
  '["交易方式","出租方式","招租方式","承租人选择方式"]',
  'leaseTradeMethod', 'form', false)
ON CONFLICT (scenario, name) DO NOTHING;

-- 顺手纠正旧登记行的展示口径（该表无代码消费，仅防止后续误读）
UPDATE rule_field
   SET label = '是否公开招租',
       extract_labels = '["招租方式","是否公开招租"]'
 WHERE scenario = 'lease' AND name = 'lease_method';
