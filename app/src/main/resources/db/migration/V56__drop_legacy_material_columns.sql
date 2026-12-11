-- ============================================================================
-- V56：删除批——物理删除被 declaration_material 原语替代的旧穷举字段与列。
-- 前置：V54 建表、V55 规则迁移、backfill_declaration_material.sql 已执行、verify_v55 全绿。
-- 保留：property_coowned / nonpublic_tenant_proof / nonpublic_intent_agreement
--       （条件事实字段，规则 D-16-182/214/215 仍在用）；
--       ownership_proof_type / office_affairs_opinion_no 等独立表单字段。
-- ============================================================================

-- 1. rule_field：物理删除旧穷举字段（A 批已 enabled=false 登记性停用）
DELETE FROM rule_field
 WHERE scenario = 'lease'
   AND (name LIKE 'material_plan_%'
        OR name = 'material_form_submitted'
        OR name LIKE 'contract_term_%'
        OR name = 'contract_terms_missing');

-- 2. lease_declaration：删除旧材料列（事实承载已迁移到 declaration_material）
ALTER TABLE lease_declaration
  DROP COLUMN IF EXISTS material_plan_submitted,
  DROP COLUMN IF EXISTS material_plan_location,
  DROP COLUMN IF EXISTS material_plan_ownership,
  DROP COLUMN IF EXISTS material_plan_status,
  DROP COLUMN IF EXISTS material_plan_reason,
  DROP COLUMN IF EXISTS material_plan_method,
  DROP COLUMN IF EXISTS material_plan_area,
  DROP COLUMN IF EXISTS material_plan_term,
  DROP COLUMN IF EXISTS material_plan_price,
  DROP COLUMN IF EXISTS material_plan_operation,
  DROP COLUMN IF EXISTS material_plan_json,
  DROP COLUMN IF EXISTS material_form_submitted,
  DROP COLUMN IF EXISTS material_checklist_json,
  DROP COLUMN IF EXISTS contract_terms_json;
