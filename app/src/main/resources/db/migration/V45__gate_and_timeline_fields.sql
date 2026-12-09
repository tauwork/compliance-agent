-- 适用性判断与流程时限字段
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS contract_type VARCHAR(32),
  ADD COLUMN IF NOT EXISTS bears_operating_risk BOOLEAN,
  ADD COLUMN IF NOT EXISTS revenue_mode VARCHAR(32),
  ADD COLUMN IF NOT EXISTS property_type VARCHAR(32),
  ADD COLUMN IF NOT EXISTS tenant_type VARCHAR(32),
  ADD COLUMN IF NOT EXISTS is_supporting_commercial BOOLEAN,
  ADD COLUMN IF NOT EXISTS policy_program VARCHAR(32),
  ADD COLUMN IF NOT EXISTS approval_date DATE,
  ADD COLUMN IF NOT EXISTS contract_signed_date DATE,
  ADD COLUMN IF NOT EXISTS upload_date DATE,
  ADD COLUMN IF NOT EXISTS welfare_assessment_result VARCHAR(32);

INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease','contract_type','合同/行为类型','enum',NULL,'["LEASE","LEND","ENTRUST","CONTRACT","JOINT","OTHER"]','["合同类型","出租方式","委托经营"]','contractType','form',true),
 ('lease','bears_operating_risk','是否承担经营风险','bool',NULL,NULL,'["经营风险"]','bearsOperatingRisk','form',false),
 ('lease','revenue_mode','收益方式','enum',NULL,'["FIXED","SHARE","OTHER"]','["固定收益","分成"]','revenueMode','form',false),
 ('lease','property_type','物业类型','enum',NULL,'["PUBLIC_HOUSING","AFFORDABLE","TALENT_HOUSING","INNOVATION_INDUSTRY","FACTORY","COMMERCIAL","OTHER"]','["公有住房","保障房","人才房","创新型产业用房","厂房"]','propertyType','form',true),
 ('lease','tenant_type','承租人类型','enum',NULL,'["STAFF","QUALIFIED_INDIVIDUAL","QUALIFIED_ENTERPRISE","OTHER"]','["本单位职工","符合条件的个人","企业"]','tenantType','form',false),
 ('lease','is_supporting_commercial','是否配建商业/配套','bool',NULL,NULL,'["配建商业","配套设施"]','isSupportingCommercial','form',false),
 ('lease','policy_program','适用政策','enum',NULL,'["HOUSING_REFORM","AFFORDABLE_HOUSING","INNOVATION_INDUSTRY","NONE"]',NULL,'policyProgram','form',false),
 ('lease','approval_date','批复日期','date',NULL,NULL,'["批复日期","备案日期"]','approvalDate','form',false),
 ('lease','contract_signed_date','合同签订日期','date',NULL,NULL,'["签订日期"]','contractSignedDate','form',false),
 ('lease','upload_date','合同上传日期','date',NULL,NULL,'["上传日期"]','uploadDate','form',false),
 ('lease','welfare_assessment_result','公益考核结果','enum',NULL,'["PASS","FAIL","UNKNOWN"]','["考核结果"]','welfareAssessmentResult','form',false)
ON CONFLICT (scenario, name) DO NOTHING;
