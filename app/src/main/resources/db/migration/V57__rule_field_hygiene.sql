-- ============================================================================
-- V57：rule_field 字典卫生——停用死字段、修正 entity_type 枚举、纠正表注释。
--
-- 背景：rule_field 无任何 Java 读取（write-only 登记表），与字段指南/白名单三源漂移。
-- 阶段1（提交 64bd7f5）已把指南↔白名单对齐；本迁移把字典侧对齐，
-- 防止未来有人把本表当字典接线时请回过时数据。
-- 定性：本表为「事实层表单/抽取映射的历史登记存档」，字段字典唯一数据源是
-- agent-module 的 field-guide.yml（prompt 指南/白名单/取值域校验均由它派生）。
--
-- 停用范围 = 当前白名单与指南都不含、全库 0 规则引用的字典行：
--   V43 登记：trade_record_no / plan_filing_no / force_majeure_clause
--   V45 登记（当年自造字段）：contract_type / bears_operating_risk / revenue_mode /
--         property_type / tenant_type / is_supporting_commercial / policy_program /
--         approval_date / contract_signed_date / upload_date / welfare_assessment_result
--   V39 登记：contract_terms_complete（V56 只删了 contract_terms_missing）
-- 照 V54 惯例登记性停用（enabled=false）而非物理删除，保留表单列名/抽取关键词的历史映射。
-- 事实层消费（表单/附件抽取/预审）走 lease_declaration 物理列，不读本表，不受影响。
-- ============================================================================

-- 1. 停用 15 个死字段行
UPDATE rule_field SET enabled = false
 WHERE scenario = 'lease'
   AND name IN (
     'trade_record_no', 'plan_filing_no', 'force_majeure_clause', 'contract_terms_complete',
     'contract_type', 'bears_operating_risk', 'revenue_mode', 'property_type', 'tenant_type',
     'is_supporting_commercial', 'policy_program', 'approval_date', 'contract_signed_date',
     'upload_date', 'welfare_assessment_result');

-- 2. entity_type 枚举补 INST_PUBLIC（政策16十五条（二）6「不含参公管理事业单位」，
--    published 规则 D-16-216 在用；代码校验与字段指南阶段1已补齐为 4 值，字典此前反向过时）
UPDATE rule_field
   SET enum_values = '["GENERAL","INST_PUBLIC","UNHOOKED","INST_ENTERPRISE"]'
 WHERE scenario = 'lease' AND name = 'entity_type';

-- 3. 表注释纠偏：原注释宣称「prompt/校验/表单/抽取共用」，从未兑现
COMMENT ON TABLE rule_field IS
  '规则字段登记存档（表单/抽取历史映射）。prompt 字段指南与校验白名单的唯一数据源是 field-guide.yml，本表不作为字典对账基准。';
