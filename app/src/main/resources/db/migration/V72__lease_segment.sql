-- 租赁条线（政府物业 / 集体物业）整体重构的 schema。
-- 条线是一等维度：知识库、规则集、政策、规则、申报单、意见单、审核场景、单据库、本体库、巡检、风险事件都带条线。
-- 不含存量业务数据回填：政策、规则、申报、审核记录等业务数据按清库重导处理，本迁移只落 schema 与维度行归一。

-- 1. 维度表：分组与条线
ALTER TABLE policy_library ADD COLUMN IF NOT EXISTS group_code VARCHAR(16);
ALTER TABLE policy_library ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE rule_set ADD COLUMN IF NOT EXISTS group_code VARCHAR(16);
ALTER TABLE rule_set ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE document_library ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE ontology_library ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);

-- 2. 业务表条线
ALTER TABLE policy ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE rule ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE lease_declaration ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE precheck_opinion ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
-- result 原为 varchar(8)，装不下 UNCONFIGURED（12 位）
ALTER TABLE precheck_opinion ALTER COLUMN result TYPE VARCHAR(16);
ALTER TABLE review_scenario ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE inspection_run ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE inspection_finding ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);
ALTER TABLE risk_event ADD COLUMN IF NOT EXISTS lease_segment VARCHAR(16);

-- 3. 政策适用维度：条线内部再按主体 / 地域 / 物业范围判定政策是否在场（数据落库，不进配置）
ALTER TABLE policy ADD COLUMN IF NOT EXISTS applicable_subject_types VARCHAR(255);
ALTER TABLE policy ADD COLUMN IF NOT EXISTS applicable_jurisdictions VARCHAR(255);
ALTER TABLE policy ADD COLUMN IF NOT EXISTS applicable_property_scopes VARCHAR(255);
ALTER TABLE lease_declaration ADD COLUMN IF NOT EXISTS subject_type VARCHAR(32);
ALTER TABLE lease_declaration ADD COLUMN IF NOT EXISTS jurisdiction VARCHAR(64);
ALTER TABLE lease_declaration ADD COLUMN IF NOT EXISTS property_scope VARCHAR(32);

-- 4. 规则审核待办：条线并入指纹公式，条线快照列与复合唯一不再需要
ALTER TABLE rule_review DROP CONSTRAINT IF EXISTS uk_rule_review_fp_segment;
ALTER TABLE rule_review DROP CONSTRAINT IF EXISTS uk_rule_review_fp;
ALTER TABLE rule_review DROP COLUMN IF EXISTS lease_segment;
ALTER TABLE rule_review ADD CONSTRAINT uk_rule_review_fp UNIQUE (fingerprint);

-- 5. 维度行归一：分组按 scenario 推导；没有条线的租赁维度行归集体条线，并补建政府条线
UPDATE policy_library
SET group_code = CASE scenario
                     WHEN 'asset' THEN 'ASSET'
                     WHEN 'guarantee' THEN 'GUARANTEE'
                     WHEN 'lease' THEN 'LEASE'
                     ELSE 'OTHER'
                 END
WHERE group_code IS NULL;

UPDATE rule_set
SET group_code = CASE scenario
                     WHEN 'asset' THEN 'ASSET'
                     WHEN 'guarantee' THEN 'GUARANTEE'
                     WHEN 'lease' THEN 'LEASE'
                     ELSE 'OTHER'
                 END
WHERE group_code IS NULL;

UPDATE policy_library SET name = '集体物业租赁', lease_segment = 'COLLECTIVE'
WHERE group_code = 'LEASE' AND lease_segment IS NULL;

INSERT INTO policy_library (category_id, name, description, scenario, group_code, lease_segment)
SELECT l.category_id, '政府物业租赁', '政府物业租赁政策', 'lease', 'LEASE', 'GOVERNMENT'
FROM policy_library l
WHERE l.group_code = 'LEASE' AND l.lease_segment = 'COLLECTIVE'
  AND NOT EXISTS (SELECT 1 FROM policy_library x
                  WHERE x.group_code = 'LEASE' AND x.lease_segment = 'GOVERNMENT');

UPDATE rule_set SET name = '集体物业租赁', lease_segment = 'COLLECTIVE'
WHERE group_code = 'LEASE' AND lease_segment IS NULL;

INSERT INTO rule_set (category_id, name, description, scenario, group_code, lease_segment)
SELECT s.category_id, '政府物业租赁', '政府物业租赁规则', 'lease', 'LEASE', 'GOVERNMENT'
FROM rule_set s
WHERE s.group_code = 'LEASE' AND s.lease_segment = 'COLLECTIVE'
  AND NOT EXISTS (SELECT 1 FROM rule_set x
                  WHERE x.group_code = 'LEASE' AND x.lease_segment = 'GOVERNMENT');

-- 正式单据库以 type_code=lease 为准，scenario 缺失时补齐，否则条线约束无从判断
UPDATE document_library SET scenario = 'lease' WHERE type_code = 'lease' AND scenario IS NULL;

UPDATE document_library SET name = '集体物业租赁', lease_segment = 'COLLECTIVE'
WHERE scenario = 'lease' AND lease_segment IS NULL;

INSERT INTO document_library (category_id, name, description, scenario, type_code, predefined, stage, lease_segment)
SELECT l.category_id, '政府物业租赁', '政府物业租赁单据', 'lease', l.type_code, l.predefined, l.stage, 'GOVERNMENT'
FROM document_library l
WHERE l.scenario = 'lease' AND l.lease_segment = 'COLLECTIVE'
  AND NOT EXISTS (SELECT 1 FROM document_library x
                  WHERE x.scenario = 'lease' AND x.lease_segment = 'GOVERNMENT');

UPDATE ontology_library SET name = '集体物业租赁', lease_segment = 'COLLECTIVE'
WHERE scenario = 'lease' AND lease_segment IS NULL;

INSERT INTO ontology_library (category_id, name, description, scenario, lease_segment)
SELECT l.category_id, '政府物业租赁', '政府物业租赁相关概念', 'lease', 'GOVERNMENT'
FROM ontology_library l
WHERE l.scenario = 'lease' AND l.lease_segment = 'COLLECTIVE'
  AND NOT EXISTS (SELECT 1 FROM ontology_library x
                  WHERE x.scenario = 'lease' AND x.lease_segment = 'GOVERNMENT');

-- 审核场景：条线与 doc_type 必须同进同出（场景的业务类型以 doc_type 为准）
UPDATE review_scenario SET doc_type = 'lease' WHERE lease_segment IS NOT NULL AND doc_type IS NULL;
UPDATE review_scenario SET lease_segment = 'COLLECTIVE' WHERE doc_type = 'lease' AND lease_segment IS NULL;

-- 6. 约束：条线与分组 / 场景互斥，租赁必填、非租赁为空
ALTER TABLE policy_library DROP CONSTRAINT IF EXISTS ck_policy_library_segment;
ALTER TABLE policy_library ADD CONSTRAINT ck_policy_library_segment CHECK (
    (group_code = 'LEASE' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (group_code <> 'LEASE' AND lease_segment IS NULL)
        OR group_code IS NULL);

ALTER TABLE rule_set DROP CONSTRAINT IF EXISTS ck_rule_set_segment;
ALTER TABLE rule_set ADD CONSTRAINT ck_rule_set_segment CHECK (
    (group_code = 'LEASE' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (group_code <> 'LEASE' AND lease_segment IS NULL)
        OR group_code IS NULL);

ALTER TABLE rule_set DROP CONSTRAINT IF EXISTS ck_rule_set_scenario;
ALTER TABLE rule_set ADD CONSTRAINT ck_rule_set_scenario CHECK (
    (group_code = 'ASSET' AND scenario = 'asset')
        OR (group_code = 'GUARANTEE' AND scenario = 'guarantee')
        OR (group_code = 'LEASE' AND scenario = 'lease')
        OR (group_code = 'OTHER' AND scenario IS NULL)
        OR group_code IS NULL);

ALTER TABLE document_library DROP CONSTRAINT IF EXISTS ck_document_library_segment;
ALTER TABLE document_library ADD CONSTRAINT ck_document_library_segment CHECK (
    (scenario = 'lease' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (scenario IS DISTINCT FROM 'lease' AND lease_segment IS NULL));

ALTER TABLE ontology_library DROP CONSTRAINT IF EXISTS ck_ontology_library_segment;
ALTER TABLE ontology_library ADD CONSTRAINT ck_ontology_library_segment CHECK (
    (scenario = 'lease' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (scenario IS DISTINCT FROM 'lease' AND lease_segment IS NULL));

ALTER TABLE policy DROP CONSTRAINT IF EXISTS ck_policy_segment;
ALTER TABLE policy ADD CONSTRAINT ck_policy_segment CHECK (
    lease_segment IS NULL OR lease_segment IN ('GOVERNMENT', 'COLLECTIVE'));

ALTER TABLE rule DROP CONSTRAINT IF EXISTS ck_rule_segment;
ALTER TABLE rule ADD CONSTRAINT ck_rule_segment CHECK (
    (scenario = 'lease' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (scenario IS DISTINCT FROM 'lease' AND lease_segment IS NULL));

ALTER TABLE lease_declaration DROP CONSTRAINT IF EXISTS ck_lease_declaration_segment;
ALTER TABLE lease_declaration ADD CONSTRAINT ck_lease_declaration_segment CHECK (
    lease_segment IN ('GOVERNMENT', 'COLLECTIVE'));

ALTER TABLE precheck_opinion DROP CONSTRAINT IF EXISTS ck_precheck_opinion_segment;
ALTER TABLE precheck_opinion ADD CONSTRAINT ck_precheck_opinion_segment CHECK (
    (scenario = 'lease' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (scenario IS DISTINCT FROM 'lease' AND lease_segment IS NULL));

ALTER TABLE review_scenario DROP CONSTRAINT IF EXISTS ck_review_scenario_segment;
ALTER TABLE review_scenario ADD CONSTRAINT ck_review_scenario_segment CHECK (
    (doc_type = 'lease' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (doc_type IS DISTINCT FROM 'lease' AND lease_segment IS NULL));

ALTER TABLE inspection_run DROP CONSTRAINT IF EXISTS ck_inspection_run_segment;
ALTER TABLE inspection_run ADD CONSTRAINT ck_inspection_run_segment CHECK (
    lease_segment IS NULL OR lease_segment IN ('GOVERNMENT', 'COLLECTIVE'));

ALTER TABLE inspection_finding DROP CONSTRAINT IF EXISTS ck_inspection_finding_segment;
ALTER TABLE inspection_finding ADD CONSTRAINT ck_inspection_finding_segment CHECK (
    (scenario = 'lease' AND lease_segment IN ('GOVERNMENT', 'COLLECTIVE'))
        OR (scenario IS DISTINCT FROM 'lease' AND lease_segment IS NULL));

ALTER TABLE risk_event DROP CONSTRAINT IF EXISTS ck_risk_event_segment;
ALTER TABLE risk_event ADD CONSTRAINT ck_risk_event_segment CHECK (
    lease_segment IS NULL OR lease_segment IN ('GOVERNMENT', 'COLLECTIVE'));

-- 7. 唯一索引：同分类同分组下，非租赁按名称唯一，租赁按条线 + 名称唯一
CREATE UNIQUE INDEX IF NOT EXISTS uk_policy_library_nonlease
    ON policy_library (category_id, group_code, name) WHERE lease_segment IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_policy_library_lease
    ON policy_library (category_id, group_code, lease_segment, name) WHERE lease_segment IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_rule_set_nonlease
    ON rule_set (category_id, group_code, name) WHERE lease_segment IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_rule_set_lease
    ON rule_set (category_id, group_code, lease_segment, name) WHERE lease_segment IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_rule_segment ON rule (scenario, lease_segment);
CREATE INDEX IF NOT EXISTS idx_policy_segment ON policy (lease_segment);
