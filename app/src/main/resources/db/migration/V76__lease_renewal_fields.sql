-- 续租场景通用租赁事实：上一轮合同基线、免租期条款、第三方评估报告核验状态
-- 新增列全部可空、不设默认值（NULL 表示未抽取到；has_rent_free_clause 不得默认 false）
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS original_lease_area_sqm NUMERIC(14,2),
  ADD COLUMN IF NOT EXISTS original_lease_term_months INTEGER,
  ADD COLUMN IF NOT EXISTS has_rent_free_clause BOOLEAN,
  ADD COLUMN IF NOT EXISTS third_party_assessment_status VARCHAR(16);
