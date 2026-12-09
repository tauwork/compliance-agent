-- 第十五条（二）1–7 申报材料结构化：出租方案提交/9 项内容、申报审批表、非公开主体证明与意向协议、共有产权。
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS material_plan_submitted BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_location BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_ownership BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_status BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_reason BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_method BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_area BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_term BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_price BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_operation BOOLEAN,
  ADD COLUMN IF NOT EXISTS material_plan_json TEXT,
  ADD COLUMN IF NOT EXISTS material_form_submitted BOOLEAN,
  ADD COLUMN IF NOT EXISTS property_coowned BOOLEAN,
  ADD COLUMN IF NOT EXISTS nonpublic_tenant_proof BOOLEAN,
  ADD COLUMN IF NOT EXISTS nonpublic_intent_agreement BOOLEAN;

INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease','material_plan_submitted','是否提交出租方案','bool',NULL,NULL,'["出租方案"]','materialPlanSubmitted','form',false),
 ('lease','material_plan_location','出租方案-拟出租物业地理位置','bool',NULL,NULL,'["地理位置","坐落","位置"]','materialPlanLocation','document',false),
 ('lease','material_plan_ownership','出租方案-产权情况','bool',NULL,NULL,'["产权情况","产权"]','materialPlanOwnership','document',false),
 ('lease','material_plan_status','出租方案-实物现状','bool',NULL,NULL,'["实物现状","现状"]','materialPlanStatus','document',false),
 ('lease','material_plan_reason','出租方案-出租理由','bool',NULL,NULL,'["出租理由","理由"]','materialPlanReason','document',false),
 ('lease','material_plan_method','出租方案-招租方式','bool',NULL,NULL,'["招租方式"]','materialPlanMethod','document',false),
 ('lease','material_plan_area','出租方案-出租面积','bool',NULL,NULL,'["出租面积","面积"]','materialPlanArea','document',false),
 ('lease','material_plan_term','出租方案-出租期限','bool',NULL,NULL,'["出租期限","期限"]','materialPlanTerm','document',false),
 ('lease','material_plan_price','出租方案-月租金评估价或底价','bool',NULL,NULL,'["评估价","底价","月租金"]','materialPlanPrice','document',false),
 ('lease','material_plan_operation','出租方案-是否以物业为主体对外委托运营','bool',NULL,NULL,'["委托运营","以物业为主体"]','materialPlanOperation','document',false),
 ('lease','material_form_submitted','是否提交申报审批表','bool',NULL,NULL,'["申报审批表","审批表"]','materialFormSubmitted','form',false),
 ('lease','property_coowned','物业是否共有产权','bool',NULL,NULL,'["共有产权","共有人"]','propertyCoowned','form',false),
 ('lease','nonpublic_tenant_proof','非公开-意向承租方主体证明','bool',NULL,NULL,'["法人证明","营业执照","身份证复印件"]','nonpublicTenantProof','document',false),
 ('lease','nonpublic_intent_agreement','非公开-意向协议','bool',NULL,NULL,'["意向协议"]','nonpublicIntentAgreement','document',false)
ON CONFLICT (scenario, name) DO NOTHING;
