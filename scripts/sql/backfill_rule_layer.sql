-- ============================================================================
-- rule.tier / rule.owner_company_key 存量回填（一次性脚本，逐环境人工执行；不新增 Flyway 迁移）
--
-- 口径：规则层级与归属从所属政策继承（clause.policy_id -> policy.owner_company_key）。
--   policy.owner_company_key 为空  -> tier='PUBLIC'，  owner_company_key=NULL
--   policy.owner_company_key 非空  -> tier='COMPANY'，owner_company_key=trim(policy.owner_company_key)
-- 幂等：按当前值对比更新，可重复执行。
-- 执行：docker exec -i pcm-postgres psql -U pcm -d pcm < scripts/sql/backfill_rule_layer.sql
-- ============================================================================

BEGIN;

UPDATE rule r
SET tier = 'COMPANY',
    owner_company_key = btrim(p.owner_company_key)
FROM clause c
JOIN policy p ON p.id = c.policy_id
WHERE r.clause_id = c.id
  AND p.owner_company_key IS NOT NULL
  AND btrim(p.owner_company_key) <> ''
  AND (r.tier IS DISTINCT FROM 'COMPANY'
       OR r.owner_company_key IS DISTINCT FROM btrim(p.owner_company_key));

UPDATE rule r
SET tier = 'PUBLIC',
    owner_company_key = NULL
FROM clause c
JOIN policy p ON p.id = c.policy_id
WHERE r.clause_id = c.id
  AND (p.owner_company_key IS NULL OR btrim(p.owner_company_key) = '')
  AND (r.tier IS DISTINCT FROM 'PUBLIC' OR r.owner_company_key IS NOT NULL);

-- 校验：结果应为 0（租赁已发布规则层级缺失数）
SELECT count(*) AS missing_rule_layer
FROM rule r
JOIN clause c ON c.id = r.clause_id
JOIN policy p ON p.id = c.policy_id
WHERE r.scenario = 'lease'
  AND r.status = 'published'
  AND (r.tier IS NULL
       OR (p.owner_company_key IS NOT NULL AND btrim(p.owner_company_key) <> ''
           AND r.owner_company_key IS NULL));

COMMIT;
