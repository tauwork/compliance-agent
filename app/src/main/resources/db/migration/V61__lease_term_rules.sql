-- 资产租赁审核需要已发布的可执行规则。
-- 《南山区政府物业管理办法》第五十三条：租赁期限一般不超过十年，特殊情况不超过二十年。

INSERT INTO rule (code, name, severity, dsl, clause_ref, clause_id, status, enabled, scenario, set_id, rule_kind)
SELECT 'L-TERM-20', '租赁期限超过二十年', '红',
       '[{"field":"lease_term_months","op":"gt","value":240}]',
       '第五十三条', c.id, 'published', true, 'lease', s.id, 'FACT'
FROM clause c
JOIN rule_set s ON s.scenario = 'lease'
WHERE c.content LIKE '租赁社会物业的租赁期限一般不超过十年%'
  AND NOT EXISTS (SELECT 1 FROM rule WHERE code = 'L-TERM-20')
ORDER BY c.id, s.id
LIMIT 1;

INSERT INTO rule (code, name, severity, dsl, clause_ref, clause_id, status, enabled, scenario, set_id, rule_kind)
SELECT 'L-TERM-10', '租赁期限超过十年', '黄',
       '[{"field":"lease_term_months","op":"gt","value":120}]',
       '第五十三条', c.id, 'published', true, 'lease', s.id, 'FACT'
FROM clause c
JOIN rule_set s ON s.scenario = 'lease'
WHERE c.content LIKE '租赁社会物业的租赁期限一般不超过十年%'
  AND NOT EXISTS (SELECT 1 FROM rule WHERE code = 'L-TERM-10')
ORDER BY c.id, s.id
LIMIT 1;

INSERT INTO rule_source (rule_id, policy_id, policy_title, clause_id, clause_no, domain, quote, generation_mode)
SELECT r.id, p.id, p.title, c.id, c.clause_no, 'lease', left(c.content, 500), 'clause'
FROM rule r
JOIN clause c ON c.id = r.clause_id
JOIN policy p ON p.id = c.policy_id
WHERE r.code IN ('L-TERM-10', 'L-TERM-20')
  AND NOT EXISTS (SELECT 1 FROM rule_source rs WHERE rs.rule_id = r.id);

INSERT INTO review_scenario_library (scenario_id, library_id)
SELECT rs.id, p.library_id
FROM review_scenario rs
JOIN policy p ON p.title = '南山区政府物业管理办法'
WHERE rs.doc_type = 'lease'
  AND p.library_id IS NOT NULL
  AND NOT EXISTS (
    SELECT 1 FROM review_scenario_library x
    WHERE x.scenario_id = rs.id AND x.library_id = p.library_id
  );
