-- 材料判定统一原语 declaration_material：行级材料核对数据（材料名是行数据，不是字段）。
-- 对应方案《材料附齐判定原语-通用化实施方案》第五节（阶段 2 事实承载）。
CREATE TABLE IF NOT EXISTS declaration_material (
  id             BIGSERIAL PRIMARY KEY,
  declaration_id BIGINT NOT NULL,        -- 关联 lease_declaration / declaration / guarantee_declaration
  decl_kind      VARCHAR(16) NOT NULL,   -- lease | asset | guarantee
  material_name  VARCHAR(255) NOT NULL,  -- 逐字来自规则（条款原文），不是字段名
  required       BOOLEAN NOT NULL DEFAULT TRUE,
  submitted      BOOLEAN,                -- NULL=未填报；命中语义见 DroolsEvalService（未确认为 true 即命中）
  contents_json  TEXT,                   -- [{"content":"...","present":null,"note":""}]
  note           TEXT,
  created_at     TIMESTAMP NOT NULL DEFAULT now(),
  UNIQUE (declaration_id, material_name)
);
CREATE INDEX IF NOT EXISTS idx_declaration_material_decl
  ON declaration_material (declaration_id);

-- rule_field 注册新原语（三域各一条；生成侧字段指南为 DecomposeService 硬编码，此处为登记性记录）
INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease',     'declaration_material', '申报材料核对区数据行（材料名写进规则 value）', 'object', NULL, NULL, NULL, NULL, 'document', false),
 ('asset',     'declaration_material', '申报材料核对区数据行（材料名写进规则 value）', 'object', NULL, NULL, NULL, NULL, 'document', false),
 ('guarantee', 'declaration_material', '申报材料核对区数据行（材料名写进规则 value）', 'object', NULL, NULL, NULL, NULL, 'document', false)
ON CONFLICT (scenario, name) DO NOTHING;

-- 登记性停用旧穷举字段（enabled 列当前无代码读取，此操作防未来误用；真正的替代见 V55 规则迁移）。
-- 范围对齐方案 2.5：material_plan_*（含 submitted）、material_form_submitted、contract_term_*。
-- property_coowned / nonpublic_tenant_proof / nonpublic_intent_agreement 是条件事实字段
-- （条件性材料 = 既有条件字段 + submitted 组合），保持启用，不在此列。
-- 先停用不删除，物理删除排在删除批（B 批迁移验证通过之后）。
UPDATE rule_field SET enabled = false
 WHERE scenario = 'lease'
   AND (name LIKE 'material_plan_%'
        OR name = 'material_form_submitted'
        OR name LIKE 'contract_term_%');
