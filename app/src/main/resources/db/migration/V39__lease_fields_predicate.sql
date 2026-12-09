-- 资产租赁事实字段 + 字段注册表 + 例外谓词
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS lease_method VARCHAR(32),
  ADD COLUMN IF NOT EXISTS nonpublic_reason VARCHAR(32),
  ADD COLUMN IF NOT EXISTS nonpublic_support VARCHAR(16),
  ADD COLUMN IF NOT EXISTS entity_type VARCHAR(32),
  ADD COLUMN IF NOT EXISTS deposit_amount NUMERIC(14,2),
  ADD COLUMN IF NOT EXISTS rent_arrears NUMERIC(14,2),
  ADD COLUMN IF NOT EXISTS appraised_rent NUMERIC(14,2),
  ADD COLUMN IF NOT EXISTS extension_months INT,
  ADD COLUMN IF NOT EXISTS rent_adjust_clause BOOLEAN,
  ADD COLUMN IF NOT EXISTS supervisor_approval_no VARCHAR(128),
  ADD COLUMN IF NOT EXISTS fiscal_filing_no VARCHAR(128),
  ADD COLUMN IF NOT EXISTS investor_approval_no VARCHAR(128),
  ADD COLUMN IF NOT EXISTS city_approval_no VARCHAR(128),
  ADD COLUMN IF NOT EXISTS lease_area_sqm NUMERIC(14,2),
  ADD COLUMN IF NOT EXISTS annual_rent NUMERIC(14,2),
  ADD COLUMN IF NOT EXISTS sublease_clause BOOLEAN;

CREATE TABLE IF NOT EXISTS rule_field (
  id             BIGSERIAL PRIMARY KEY,
  scenario       VARCHAR(16) NOT NULL,
  name           VARCHAR(64) NOT NULL,
  label          VARCHAR(64),
  type           VARCHAR(16),
  unit           VARCHAR(16),
  enum_values    TEXT,
  extract_labels TEXT,
  form_field     VARCHAR(64),
  fact_source    VARCHAR(16),
  required       BOOLEAN DEFAULT false,
  enabled        BOOLEAN DEFAULT true,
  created_at     TIMESTAMP DEFAULT now(),
  CONSTRAINT uk_rule_field UNIQUE (scenario, name)
);

INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease','lease_method','招租方式','enum',NULL,'["PUBLIC","NON_PUBLIC"]','["招租方式","出租方式","交易方式"]','leaseMethod','form',true),
 ('lease','pricing_mode','定价方式','enum',NULL,'["COMPETITIVE","NEGOTIATED"]','["定价方式","计价方式"]','pricingMode','form',false),
 ('lease','nonpublic_reason','非公开理由','enum',NULL,'["R1","R2","R3","R4","R5","R6","UNSPECIFIED"]','["非公开理由","非公开情形","出租理由"]','nonpublicReason','form',false),
 ('lease','nonpublic_support','非公开材料','enum',NULL,'["COMPLETE","MISSING"]','["证明材料","说明材料"]','nonpublicSupport','form',false),
 ('lease','nonpublic_lawfulness','非公开合法性','enum',NULL,'["LAWFUL","UNLAWFUL","UNVERIFIED"]',NULL,NULL,'derived',false),
 ('lease','entity_type','单位类型','enum',NULL,'["GENERAL","UNHOOKED","INST_ENTERPRISE"]','["单位性质","主体类型"]','entityType','form',false),
 ('lease','lease_term_months','租期（月）','number','月',NULL,'["租期","租赁期限"]','leaseTermMonths','form',true),
 ('lease','extension_months','延续执行（月）','number','月',NULL,'["延续期限","顺延期限"]','extensionMonths','form',false),
 ('lease','monthly_rent','租金（万元/月）','number','万元/月',NULL,'["月租金","租金"]','monthlyRent','form',false),
 ('lease','market_rent_ref','市场参考租金（万元/月）','number','万元/月',NULL,'["市场参考租金"]','marketRentRef','form',false),
 ('lease','appraised_rent','评估租金（万元/月）','number','万元/月',NULL,'["评估价","评估租金"]','appraisedRent','form',false),
 ('lease','deposit_amount','押金（万元）','number','万元',NULL,'["押金","保证金"]','depositAmount','form',false),
 ('lease','rent_arrears','欠租（万元）','number','万元',NULL,'["拖欠租金","欠租"]','rentArrears','form',false),
 ('lease','is_renewal','是否续租','bool',NULL,NULL,'["续租","续签"]','isRenewal','form',false),
 ('lease','lease_area_sqm','面积（㎡）','number','㎡',NULL,'["建筑面积","面积"]','leaseAreaSqm','form',false),
 ('lease','annual_rent','年租金（万元）','number','万元',NULL,'["年租金"]','annualRent','form',false),
 ('lease','rent_adjust_clause','约定年度调租','bool',NULL,NULL,'["调整租金","调租"]','rentAdjustClause','form',false),
 ('lease','sublease_clause','约定不得转租','bool',NULL,NULL,'["转租"]','subleaseClause','form',false),
 ('lease','supervisor_approval_no','主管部门批复','string',NULL,NULL,'["批复","审批"]','supervisorApprovalNo','form',false),
 ('lease','fiscal_filing_no','财政备案号','string',NULL,NULL,'["备案号","备案"]','fiscalFilingNo','form',false),
 ('lease','investor_approval_no','出资单位审批','string',NULL,NULL,'["出资单位审批","管理人审批"]','investorApprovalNo','form',false),
 ('lease','city_approval_no','政府同意文号','string',NULL,NULL,'["市政府同意","区政府同意"]','cityApprovalNo','form',false),
 ('lease','resolution_no','决议/审批文号','string',NULL,NULL,'["决议编号","决议文号","决策决议编号"]','resolutionNo','form',false),
 ('lease','contract_terms_complete','合同条款齐全','bool',NULL,NULL,'["合同条款"]',NULL,'document',false),
 ('lease','property_status','物业状态','enum',NULL,'["NORMAL","SEIZED","DANGEROUS","DISPUTE","COOWNER_REFUSED","OFFICE"]','["查封","危房","权属","共有","办公用房"]',NULL,'document',false)
ON CONFLICT (scenario, name) DO NOTHING;

CREATE TABLE IF NOT EXISTS rule_predicate (
  id             BIGSERIAL PRIMARY KEY,
  policy_id      BIGINT,
  code           VARCHAR(64) NOT NULL,
  name           VARCHAR(128),
  article_no     VARCHAR(32),
  value_type     VARCHAR(16),
  branches       TEXT NOT NULL,
  enabled        BOOLEAN DEFAULT true,
  created_at     TIMESTAMP DEFAULT now()
);

INSERT INTO rule_predicate (policy_id, code, name, article_no, value_type, branches)
SELECT NULL, 'NONPUBLIC_LAWFUL', '非公开招租合法情形', '第十二条', 'ENUM',
'[{"branch":"R1","dsl":[{"field":"nonpublic_reason","op":"eq","value":"R1"}],"support":"nonpublic_support"},
  {"branch":"R2","dsl":[{"field":"nonpublic_reason","op":"eq","value":"R2"}],"support":"nonpublic_support"},
  {"branch":"R3","dsl":[{"field":"nonpublic_reason","op":"eq","value":"R3"}],"support":"nonpublic_support"},
  {"branch":"R4","dsl":[{"field":"nonpublic_reason","op":"eq","value":"R4"},{"field":"lease_term_months","op":"lte","value":6}]},
  {"branch":"R5","dsl":[{"field":"nonpublic_reason","op":"eq","value":"R5"}],"support":"nonpublic_support"},
  {"branch":"R6","dsl":[{"field":"nonpublic_reason","op":"eq","value":"R6"}],"evidence":"city_approval_no"}]'
WHERE NOT EXISTS (SELECT 1 FROM rule_predicate WHERE code = 'NONPUBLIC_LAWFUL');

COMMENT ON TABLE rule_field IS '规则字段注册表：prompt/校验/表单/抽取共用';
COMMENT ON TABLE rule_predicate IS '例外谓词：第十二条非公开合法情形';
