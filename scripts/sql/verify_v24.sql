-- V24 验收脚本：全程单事务 + 保存点，最后 ROLLBACK，不落任何数据。
-- 前置：目标库已 apply V21/V22/V23，且本文件与 V24 迁移已拷入容器 /tmp/v24。
--   docker cp app/src/main/resources/db/migration/V24__eval_scoring_output.sql pcm-postgres:/tmp/v24/
--   docker cp scripts/sql/verify_v24.sql pcm-postgres:/tmp/v24/
--   docker exec -e PGCLIENTENCODING=UTF8 -i pcm-postgres \
--     sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f /tmp/v24/verify_v24.sql'
-- 预期：
--   R1 含完整 verdict 的行 INSERT 成功；
--   R2 answer_full 与 answer_sha256 不匹配 → 被 V23 ck_eval_case_answer_full_integrity 拒；
--   R3 error 非空但 recall_any 为 NULL → 被 V23 ck_eval_case_error_has_verdict 拒；
--   R4 error 非空且 recall_any=FALSE → 成功；
--   R5 末行两张表都是 0 行（回滚干净）。

\set ON_ERROR_STOP on
BEGIN;
\i /tmp/v24/V24__eval_scoring_output.sql

\echo ''
\echo '--- [R0] 新列已存在'
SELECT column_name, data_type, is_nullable
FROM information_schema.columns
WHERE table_name = 'eval_case_result'
  AND column_name IN ('answer_scoring_input_digest','score_version','verdict','top1',
                      'hit_at_1','hit_at_3','hit_at_5','mrr_at_5','ndcg_at_5',
                      'observed_failure_reason','failure_secondary',
                      'polluted_detail','forbidden_hits_detail')
ORDER BY column_name;

\echo ''
\echo '--- 造父行'
SELECT 'golden原文' AS gtext \gset
SELECT encode(sha256(convert_to(:'gtext','UTF8')),'hex') AS gsha \gset
INSERT INTO eval_run
 (experiment_id, eval_user_id, wrote_conversation, status, golden_sha256, golden_version, config_hash,
  config_snapshot, golden_snapshot, planned_trial_count, trial_count, planned_case_count)
VALUES
 (NULL, 9001, true, 'pending', :'gsha', 'v3', 'cfg-hash', '{}'::jsonb,
  jsonb_build_object('sha256', :'gsha', 'version','v3','text',:'gtext'), 1, 0, 2)
RETURNING id AS run_id \gset
INSERT INTO eval_trial (run_id, experiment_label, llm_label, qa_enabled, planned_case_count)
VALUES (:run_id, 'E1', 'none', false, 2)
RETURNING id AS trial_id \gset

\echo ''
\echo '--- [R1] 期望成功：完整 verdict + 正确 sha'
SELECT '完整答案文本第8条' AS atext \gset
SELECT encode(sha256(convert_to(:'atext','UTF8')),'hex') AS asha \gset
INSERT INTO eval_case_result
 (trial_id, case_id, split, question, answer_full, answer_chars, answer_sha256,
  sources, recall_any, verified, failure_reason,
  answer_scoring_input_digest, score_version, verdict, top1,
  hit_at_1, hit_at_3, hit_at_5, mrr_at_5, ndcg_at_5,
  polluted_detail, forbidden_hits_detail)
VALUES
 (:trial_id, 'Q01A', 'dev', '测试题', :'atext', char_length(:'atext'), :'asha',
  '[{"policy":"政策A","clauseNo":"第8条"}]'::jsonb, true, true, 'pass',
  repeat('a',64), 'java-casejudge-1.0',
  '{"id":"Q01A","top1":"第8条","recallAny":true,"polluted":["政策B"],"forbiddenHits":["政策A·第14条"]}'::jsonb,
  '第8条', true, true, true, 1.0, 1.0,
  '["政策B"]'::jsonb, '["政策A·第14条"]'::jsonb)
RETURNING id, case_id, score_version, top1, verdict->>'top1' AS verdict_top1,
          jsonb_array_length(polluted_detail) AS polluted_n;

\set ON_ERROR_STOP off
SAVEPOINT sp_bad_sha;
\echo ''
\echo '--- [R2] 期望失败：answer_full 与 sha 不匹配（ck_eval_case_answer_full_integrity）'
INSERT INTO eval_case_result
 (trial_id, case_id, split, question, answer_full, answer_sha256, recall_any, verdict)
VALUES (:trial_id, 'Q01B', 'dev', '测试题', :'atext', repeat('0',64), false, '{"id":"Q01B"}'::jsonb);
ROLLBACK TO SAVEPOINT sp_bad_sha;

SAVEPOINT sp_bad_verdict;
\echo ''
\echo '--- [R3] 期望失败：error 非空但 recall_any 为 NULL（ck_eval_case_error_has_verdict）'
INSERT INTO eval_case_result
 (trial_id, case_id, split, question, answer_full, answer_sha256, error, recall_any)
VALUES (:trial_id, 'Q01B', 'dev', '测试题', :'atext', :'asha', 'TimeoutError: timed out', NULL);
ROLLBACK TO SAVEPOINT sp_bad_verdict;

\set ON_ERROR_STOP on
\echo ''
\echo '--- [R4] 期望成功：error 非空且 recall_any 显式 FALSE，error 原文不被截断'
INSERT INTO eval_case_result
 (trial_id, case_id, split, question, answer_full, answer_sha256, error, recall_any, score_version)
VALUES (:trial_id, 'Q01B', 'dev', '测试题', :'atext', :'asha',
        'RemoteDisconnected: Remote end closed connection without response', false, 'java-casejudge-1.0')
RETURNING case_id, error, recall_any;

ROLLBACK;
\echo ''
\echo '--- [R5] 回滚后两张表应为 0 行'
SELECT (SELECT count(*) FROM eval_case_result) AS case_rows,
       (SELECT count(*) FROM eval_run) AS run_rows;
