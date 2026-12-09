-- 清理历史演示种子（V1/V3 会种入资产处置、担保、租赁演示政策与 R/G/L 规则）。
-- 新库执行顺序：V1/V3 种入 → V42 删除，保证默认环境只有真实政策。
CREATE TEMP TABLE tmp_demo_policy AS
SELECT id FROM policy WHERE title LIKE '%演示版%';

CREATE TEMP TABLE tmp_demo_clause AS
SELECT id FROM clause WHERE policy_id IN (SELECT id FROM tmp_demo_policy);

CREATE TEMP TABLE tmp_demo_rule AS
SELECT id FROM rule
WHERE code IN ('R1','R2','R3','R4','R5','G1','G2','G3','G4','L1','L2','L3','L4')
   OR clause_id IN (SELECT id FROM tmp_demo_clause);

DELETE FROM review_scenario_rule WHERE rule_id IN (SELECT id FROM tmp_demo_rule);
DELETE FROM rule_source WHERE rule_id IN (SELECT id FROM tmp_demo_rule);
DELETE FROM rule WHERE id IN (SELECT id FROM tmp_demo_rule);

DELETE FROM control_point
WHERE obligation_id IN (SELECT id FROM obligation WHERE clause_id IN (SELECT id FROM tmp_demo_clause));
DELETE FROM ontology_placement
WHERE obligation_id IN (SELECT id FROM obligation WHERE clause_id IN (SELECT id FROM tmp_demo_clause));
DELETE FROM obligation WHERE clause_id IN (SELECT id FROM tmp_demo_clause);

DELETE FROM policy_chunk_embedding
WHERE chunk_id IN (SELECT id FROM policy_chunk WHERE policy_id IN (SELECT id FROM tmp_demo_policy));
DELETE FROM embedding_job
WHERE chunk_id IN (SELECT id FROM policy_chunk WHERE policy_id IN (SELECT id FROM tmp_demo_policy));
DELETE FROM policy_qa WHERE policy_id IN (SELECT id FROM tmp_demo_policy);
DELETE FROM policy_chunk WHERE policy_id IN (SELECT id FROM tmp_demo_policy);
DELETE FROM clause WHERE policy_id IN (SELECT id FROM tmp_demo_policy);
DELETE FROM policy_source_file WHERE policy_id IN (SELECT id FROM tmp_demo_policy);
DELETE FROM policy WHERE id IN (SELECT id FROM tmp_demo_policy);

DROP TABLE tmp_demo_rule;
DROP TABLE tmp_demo_clause;
DROP TABLE tmp_demo_policy;
