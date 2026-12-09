-- 条款项处置（P0）：不再把所有“没有规则”都叫 gap
ALTER TABLE clause_rule_status
  ADD COLUMN IF NOT EXISTS disposition VARCHAR(24);

UPDATE clause_rule_status s
SET disposition = CASE
  WHEN s.outcome = 'generated' THEN 'RULE'
  WHEN s.role = 'DEFINITION' THEN 'NOT_APPLICABLE'
  WHEN s.role = 'PERMISSION' AND c.clause_no = '第十二条' THEN 'PREDICATE'
  WHEN s.role = 'PERMISSION' THEN 'NOT_APPLICABLE'
  WHEN s.item_no = '0' THEN 'NOT_APPLICABLE'
  WHEN c.clause_no = '第二十一条' THEN 'CHECKLIST'
  WHEN s.role = 'PROCEDURE' THEN 'CHECKLIST'
  WHEN c.clause_no IN ('第一条','第二条','第三条','第七条','第九条','第十条','第三十六条','第三十七条','第三十八条')
    THEN 'NOT_APPLICABLE'
  WHEN c.clause_no IN ('第十五条','第十六条','第十八条','第十九条','第二十条','第二十五条','第二十八条','第三十条')
    THEN 'CHECKLIST'
  WHEN c.clause_no IN ('第八条','第十三条','第二十三条','第二十四条','第三十一条','第三十二条','第三十三条','第三十四条')
    THEN 'MANUAL'
  WHEN c.clause_no IN ('第六条','第十一条','第十二条','第二十二条','第二十六条','第二十七条','第二十九条','第三十五条')
    THEN 'PENDING_ANNOTATION'
  ELSE 'PENDING_ANNOTATION'
END
FROM clause c
WHERE c.id = s.clause_id;

CREATE INDEX IF NOT EXISTS idx_clause_rule_status_disposition
  ON clause_rule_status (policy_id, disposition);
