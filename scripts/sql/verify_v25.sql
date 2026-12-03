-- V25 验收脚本：只写文件，未在本次任务中执行（按 team-lead 的禁库指令）。
-- 待授权后用法：
--   docker cp app/src/main/resources/db/migration/V25__eval_experiment_llm_zero.sql pcm-postgres:/tmp/v25/
--   docker cp scripts/sql/verify_v25.sql pcm-postgres:/tmp/v25/
--   docker exec -e PGCLIENTENCODING=UTF8 -i pcm-postgres \
--     sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f /tmp/v25/verify_v25.sql'
-- 预期：R1/R2/R3 三行都 INSERT 成功；R4 65 个 id 被 ck_eval_exp_llms 拒；R5 回滚后 0 行。

\set ON_ERROR_STOP on
BEGIN;
\i /tmp/v25/V25__eval_experiment_llm_zero.sql

\echo ''
\echo '--- [R0] 约束定义'
SELECT pg_get_constraintdef(oid) AS ck_eval_exp_llms
FROM pg_constraint WHERE conname = 'ck_eval_exp_llms';

\echo ''
\echo '--- [R1] NULL = 未指定（全部 LLM），期望成功'
INSERT INTO eval_experiment (name, llm_provider_ids, include_no_llm, repeat, warmup, split_filter)
VALUES ('v25_verify_null', NULL, true, 1, 0, 'dev')
RETURNING name, llm_provider_ids;

\echo ''
\echo '--- [R2] {} = 明确零个 LLM，期望成功'
INSERT INTO eval_experiment (name, llm_provider_ids, include_no_llm, repeat, warmup, split_filter)
VALUES ('v25_verify_empty', '{}'::bigint[], true, 1, 0, 'dev')
RETURNING name, llm_provider_ids, cardinality(llm_provider_ids) AS n_llms;

\echo ''
\echo '--- [R3] {1} = 指定 LLM，期望成功'
INSERT INTO eval_experiment (name, llm_provider_ids, include_no_llm, repeat, warmup, split_filter)
VALUES ('v25_verify_one', '{1}'::bigint[], true, 1, 0, 'dev')
RETURNING name, llm_provider_ids;

\set ON_ERROR_STOP off
\echo ''
\echo '--- [R4] 65 个 id，期望被 ck_eval_exp_llms 拒'
INSERT INTO eval_experiment (name, llm_provider_ids, include_no_llm, repeat, warmup, split_filter)
VALUES ('v25_verify_too_many',
        (SELECT array_agg(g)::bigint[] FROM generate_series(1,65) g),
        true, 1, 0, 'dev');

\set ON_ERROR_STOP on
ROLLBACK;
\echo ''
\echo '--- [R5] 回滚后应为 0 行'
SELECT count(*) AS rows_after_rollback
FROM eval_experiment WHERE name LIKE 'v25_verify_%';
