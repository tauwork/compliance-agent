-- 附件抽取：合同必备条款 + 第十五条申报材料清单
ALTER TABLE lease_declaration
  ADD COLUMN IF NOT EXISTS contract_terms_json TEXT,
  ADD COLUMN IF NOT EXISTS material_checklist_json TEXT,
  ADD COLUMN IF NOT EXISTS extraction_source VARCHAR(16),
  ADD COLUMN IF NOT EXISTS extraction_note VARCHAR(512),
  ADD COLUMN IF NOT EXISTS internal_decision_done VARCHAR(16),
  ADD COLUMN IF NOT EXISTS ownership_proof_type VARCHAR(16),
  ADD COLUMN IF NOT EXISTS office_affairs_opinion_no VARCHAR(128),
  ADD COLUMN IF NOT EXISTS qualification_conditions BOOLEAN,
  ADD COLUMN IF NOT EXISTS legal_review_no VARCHAR(128);

-- 自造词彻底移除（V44 漏掉的定价方式）
DELETE FROM rule_field WHERE scenario = 'lease' AND name = 'pricing_mode';

INSERT INTO rule_field (scenario, name, label, type, unit, enum_values, extract_labels, form_field, fact_source, required)
VALUES
 ('lease','internal_decision_done','内部决策履行','enum',NULL,'["DONE","NOT_DONE","UNKNOWN"]','["内部决策","集体决策","会议纪要"]','internalDecisionDone','form',false),
 ('lease','ownership_proof_type','权属证明材料','enum',NULL,'["CERT","COMMITMENT","NONE"]','["房屋所有权证","权属证明","承诺函"]','ownershipProofType','form',false),
 ('lease','office_affairs_opinion_no','机关事务部门意见','string',NULL,NULL,'["机关事务","机关事务管理部门意见"]','officeAffairsOpinionNo','document',false),
 ('lease','qualification_conditions','是否设置承租资格条件','bool',NULL,NULL,'["资格条件","承租条件"]','qualificationConditions','form',false),
 ('lease','legal_review_no','法制机构意见','string',NULL,NULL,'["法制机构","合法性审查"]','legalReviewNo','document',false),
 ('lease','contract_term_party','合同条款-当事人及住所','bool',NULL,NULL,'["甲方","乙方","出租人","承租人","住所"]',NULL,'document',false),
 ('lease','contract_term_property','合同条款-物业基本情况','bool',NULL,NULL,'["坐落","建筑面积","结构","装修","附属设施"]',NULL,'document',false),
 ('lease','contract_term_use_term','合同条款-用途和期限','bool',NULL,NULL,'["租赁用途","租赁期限","租期"]',NULL,'document',false),
 ('lease','contract_term_rent','合同条款-租金及调整支付','bool',NULL,NULL,'["租金","调整","支付"]',NULL,'document',false),
 ('lease','contract_term_delivery','合同条款-交付日期','bool',NULL,NULL,'["交付"]',NULL,'document',false),
 ('lease','contract_term_repair','合同条款-使用要求和修缮责任','bool',NULL,NULL,'["修缮","维修"]',NULL,'document',false),
 ('lease','contract_term_safety','合同条款-安全管理责任','bool',NULL,NULL,'["安全"]',NULL,'document',false),
 ('lease','contract_term_sublease','合同条款-转租约定','bool',NULL,NULL,'["转租"]',NULL,'document',false),
 ('lease','contract_term_return_state','合同条款-返还状态和增添物','bool',NULL,NULL,'["返还","增添物","腾退"]',NULL,'document',false),
 ('lease','contract_term_change_terminate','合同条款-变更解除条件','bool',NULL,NULL,'["变更","解除"]',NULL,'document',false),
 ('lease','contract_term_breach','合同条款-违约责任','bool',NULL,NULL,'["违约"]',NULL,'document',false),
 ('lease','contract_term_dispute','合同条款-纠纷解决方式','bool',NULL,NULL,'["争议","纠纷","仲裁","诉讼"]',NULL,'document',false),
 ('lease','contract_term_law','合同条款-法律适用','bool',NULL,NULL,'["法律适用","适用法律"]',NULL,'document',false),
 ('lease','contract_terms_missing','合同缺失条款','string',NULL,NULL,NULL,NULL,'derived',false)
ON CONFLICT (scenario, name) DO NOTHING;
