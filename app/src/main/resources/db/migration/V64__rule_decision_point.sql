-- decisionView：规则挂接判定点/角色。判定点目录是纯域词汇（lease-decision-view.yml），
-- 这里只做表结构 + 存量数据回填；数据事实（规则↔判定点）进库，代码与 yml 不出现规则 code。
ALTER TABLE rule ADD COLUMN decision_point varchar(32);
ALTER TABLE rule ADD COLUMN decision_role  varchar(32);
CREATE INDEX idx_rule_decision_point ON rule(decision_point);

-- 存量回填（租赁规则集，含 draft 的 D-4-10；发布校验只管增量）
UPDATE rule SET decision_point='ADMISSION'        WHERE code IN ('D-4-1','D-4-2','D-4-3','D-4-4','D-4-5','D-4-11','D-4-12');
UPDATE rule SET decision_point='PATH_GATE', decision_role='THRESHOLD'  WHERE code IN ('D-1-2','D-2-1','D-2-2','D-2-3','D-3-1','D-3-2','D-3-3','D-4-6','D-4-22');
UPDATE rule SET decision_point='PATH_GATE', decision_role='EXPIRY'     WHERE code = 'D-3-20';
UPDATE rule SET decision_point='BELOW_THRESHOLD', decision_role='REGISTRATION' WHERE code = 'D-3-4';
UPDATE rule SET decision_point='EXCEPTION'        WHERE code IN ('D-4-8','D-4-13','D-4-14');
UPDATE rule SET decision_point='SCHEME'           WHERE code IN ('D-2-4','D-2-5','D-3-5');
UPDATE rule SET decision_point='PRICE'            WHERE code IN ('D-2-13','D-3-6','D-3-7');
UPDATE rule SET decision_point='DECISION'         WHERE code IN ('D-2-16','D-3-9','D-4-23');
UPDATE rule SET decision_point='SCHEME_PUBLICITY' WHERE code IN ('D-2-17','D-3-10');
UPDATE rule SET decision_point='APPROVAL', decision_role='CORE_CHANGE' WHERE code IN ('D-4-18','D-4-19');
UPDATE rule SET decision_point='FILING'           WHERE code IN ('D-4-7','D-4-10','D-4-15','D-4-16','D-4-17');
UPDATE rule SET decision_point='PLATFORM_NOTICE'  WHERE code IN ('D-2-18','D-2-20','D-2-21','D-2-22','D-3-11','D-3-12','D-3-13','D-3-14','D-3-15');
UPDATE rule SET decision_point='AWARD'            WHERE code IN ('D-3-16','D-3-17');
UPDATE rule SET decision_point='CONTRACT', decision_role='TRANSITION'  WHERE code = 'D-4-21';
UPDATE rule SET decision_point='CONTRACT'         WHERE code IN ('D-1-1','D-2-15','D-3-8','D-3-19','D-4-9','D-4-20');
