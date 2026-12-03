-- V23 验收脚本：全程单个事务，最后 ROLLBACK，不落任何数据。
-- 用法（宿主机无 psql 时）：
--   docker exec pcm-postgres mkdir -p /tmp/v23
--   docker cp app/src/main/resources/db/migration/V21__eval_console.sql pcm-postgres:/tmp/v23/
--   docker cp app/src/main/resources/db/migration/V23__eval_case_result_scoring_fields.sql pcm-postgres:/tmp/v23/
--   docker cp scripts/sql/verify_v23.sql pcm-postgres:/tmp/v23/
--   docker exec -e PGCLIENTENCODING=UTF8 -i pcm-postgres \
--     sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f /tmp/v23/verify_v23.sql'
-- 预期：R1-R7 全部符合"期望"注释；末行 to_regclass 两列为空（回滚干净）。
\set ON_ERROR_STOP on

\echo ''
\echo '########## BEGIN ##########'
BEGIN;

\echo '--- [0] 应用 V21（模拟当前线上版本：eval_* 表由此建出）'
\i /tmp/v23/V21__eval_console.sql
\echo '--- [0b] 确认 V21 之后表已存在'
SELECT to_regclass('eval_case_result') AS eval_case_result,
       to_regclass('eval_run')        AS eval_run;

\echo ''
\echo '--- [1] 应用 V23 本迁移'
\i /tmp/v23/V23__eval_case_result_scoring_fields.sql

\set ON_ERROR_STOP off

\echo ''
\echo '########## R1：sha256(convert_to(...)) 核心函数可用 ##########'
SELECT encode(sha256(convert_to('测试', 'UTF8')), 'hex')        AS sha_测试,
       encode(sha256(convert_to('扩展B区汉字', 'UTF8')), 'hex') AS sha_扩展B区汉字;
\echo '--- 对照：Python hashlib 独立算出的 测试 = 6aa8f49cc992dfd75a114269ed26de0ad6d4e7d7a70d9c8afb3d7a57a88a73ed'

\echo ''
\echo '--- 造父行（eval_user_id 必须 >= 9000；golden_snapshot 必须与 golden_sha256 自洽）'
SELECT '{"meta":{"version":"v3"},"cases":[]}' AS gtext \gset
SELECT encode(sha256(convert_to(:'gtext', 'UTF8')), 'hex') AS gsha \gset
\echo 'golden text =' :'gtext' '｜ sha =' :gsha

\echo '--- 负例：golden 快照 text 与 golden_sha256 不自洽 → 必须被 ck_eval_run_golden_snapshot_integrity 拒'
SAVEPOINT sg0;
INSERT INTO eval_run (eval_user_id, golden_sha256, config_hash, config_snapshot, golden_snapshot)
VALUES (9001, :'gsha', repeat('b', 64), '{}'::jsonb,
        jsonb_build_object('sha256', :'gsha', 'version', 'v3',
                           'text', '{"meta":{"version":"v3"},"cases":[1]}'));
ROLLBACK TO SAVEPOINT sg0;

INSERT INTO eval_run (eval_user_id, golden_sha256, config_hash, config_snapshot, golden_snapshot)
VALUES (9001, :'gsha', repeat('b', 64), '{}'::jsonb,
        jsonb_build_object('sha256', :'gsha', 'version', 'v3', 'path', '/tmp/golden.json', 'text', :'gtext'))
RETURNING id AS run_id \gset
INSERT INTO eval_trial (run_id, experiment_label, llm_label, qa_enabled)
VALUES (:run_id, 'E4', 'none', false)
RETURNING id AS trial_id \gset
\echo 'run_id =' :run_id '｜ trial_id =' :trial_id

\echo ''
\echo '########## R2：answer_full 与 answer_sha256 不匹配 → 必须被拒 ##########'
\echo '（answer_full=''短''，sha 却是 ''测试'' 的 sha；answer_chars 故意写 8517）'
SAVEPOINT s2;
INSERT INTO eval_case_result (trial_id, case_id, split, question, answer_full, answer_sha256, answer_chars)
VALUES (:trial_id, 'D02', 'l0', '这题问什么', '短',
        '6aa8f49cc992dfd75a114269ed26de0ad6d4e7d7a70d9c8afb3d7a57a88a73ed', 8517);
ROLLBACK TO SAVEPOINT s2;

\echo ''
\echo '########## R3：含补充平面字符 U+20000（𠀀）且 sha 正确 → 必须成功 ##########'
\echo '（answer_chars 故意写 2 = Java String.length()，PG length() 为 1；长度不参与约束，故不得拦）'
SELECT chr(131072)                               AS 生僻字,
       length(chr(131072))                       AS pg_length_codepoint,
       octet_length(chr(131072))                 AS utf8_bytes,
       encode(sha256(convert_to(chr(131072), 'UTF8')), 'hex') AS sha_正确值;

SAVEPOINT s3;
INSERT INTO eval_case_result (trial_id, case_id, split, question, answer_full, answer_sha256, answer_chars)
VALUES (:trial_id, 'D03', 'l0', '生僻字题', chr(131072),
        'b7f1d99f1b642c1c4d9aa82cc46b4f180698f0c85b3c4064acd12adbef9b0590', 2);
\echo '↑ 期望：INSERT 0 1（成功）'
RELEASE SAVEPOINT s3;

\echo ''
\echo '########## R4：error 非空但 recall_any 为 NULL → 必须被拒 ##########'
SAVEPOINT s4;
INSERT INTO eval_case_result (trial_id, case_id, split, question, answer_full, answer_sha256, error)
VALUES (:trial_id, 'D04', 'l0', '超时题', '短',
        '4ca8d4f77574e43a0b515436ee0a86ca80c4f397ac1fc1b396ec05eaedef3d7d', 'timeout');
ROLLBACK TO SAVEPOINT s4;

\echo '--- 对照：同一条 error 行，但 recall_any 显式写 FALSE → 必须成功'
SAVEPOINT s4b;
INSERT INTO eval_case_result (trial_id, case_id, split, question, answer_full, answer_sha256, error, recall_any)
VALUES (:trial_id, 'D04', 'l0', '超时题', '短',
        '4ca8d4f77574e43a0b515436ee0a86ca80c4f397ac1fc1b396ec05eaedef3d7d', 'timeout', FALSE);
\echo '↑ 期望：INSERT 0 1（成功）'
RELEASE SAVEPOINT s4b;

\echo ''
\echo '########## R5：同 (trial_id, case_id) 插两行 → 必须被拒（uk_eval_case）##########'
SAVEPOINT s5;
INSERT INTO eval_case_result (trial_id, case_id, split, question, answer_full, answer_sha256)
VALUES (:trial_id, 'D05', 'l0', '重复题', '短',
        '4ca8d4f77574e43a0b515436ee0a86ca80c4f397ac1fc1b396ec05eaedef3d7d');
\echo '↑ 期望：INSERT 0 1（第一行成功）'
INSERT INTO eval_case_result (trial_id, case_id, split, question, answer_full, answer_sha256)
VALUES (:trial_id, 'D05', 'l0', '重复题', '短',
        '4ca8d4f77574e43a0b515436ee0a86ca80c4f397ac1fc1b396ec05eaedef3d7d');
\echo '↑ 期望：ERROR 23505（第二行被唯一索引拒）'
ROLLBACK TO SAVEPOINT s5;

\echo ''
\echo '########## R6a：eval_case_result 的 CHECK 约束 ##########'
SELECT conname, pg_get_constraintdef(oid) AS def
FROM pg_constraint
WHERE conrelid = 'eval_case_result'::regclass AND contype = 'c'
ORDER BY conname;

\echo '########## R6b：eval_run 的 golden 快照约束 ##########'
SELECT conname, pg_get_constraintdef(oid) AS def
FROM pg_constraint
WHERE conrelid = 'eval_run'::regclass AND conname = 'ck_eval_run_golden_snapshot_integrity';

\echo ''
\echo '########## R7：表注释 ##########'
SELECT obj_description('eval_case_result'::regclass) AS table_comment;

\echo ''
\echo '########## R7b：列注释（原文）##########'
SELECT a.attname AS col,
       col_description('eval_case_result'::regclass, a.attnum) AS comment
FROM pg_attribute a
WHERE a.attrelid = 'eval_case_result'::regclass
  AND a.attnum > 0 AND NOT a.attisdropped
  AND col_description('eval_case_result'::regclass, a.attnum) IS NOT NULL
ORDER BY a.attnum;

\echo ''
\echo '########## R7c：eval_run.golden_snapshot 注释 ##########'
SELECT col_description('eval_run'::regclass,
                       (SELECT attnum FROM pg_attribute
                        WHERE attrelid = 'eval_run'::regclass AND attname = 'golden_snapshot')) AS comment;

\echo ''
\echo '########## R8：error 超 64 字符必须成功且原文一字不差 ##########'
\echo '（V23 把 error 从 VARCHAR(64) 改成 TEXT 的唯一目的：'
\echo '  PG 的 VARCHAR(64) 超长是 22001 报错拒绝，不是截断——一条 66 字符的'
\echo '  RemoteDisconnected: Remote end closed connection without response 就能让整次 run 半途硬中断）'
\echo '（不能只验"能插进去"：用 substr 兜底也能插进去，但原文没了。'
\echo '  error 是两侧逐题对账字段，差一个字对账即挂；故同时验 length=200 且 error=repeat(''E'',200)）'
\echo '（注意与 L43/L49 的 repeat(''b'',64) 不同：那是 config_hash 的定长填充，与本用例无关）'
INSERT INTO eval_case_result (trial_id, case_id, split, question, answer_full, answer_sha256, error, recall_any)
VALUES (:trial_id, 'D08', 'l0', '超长 error 题', '短',
        '4ca8d4f77574e43a0b515436ee0a86ca80c4f397ac1fc1b396ec05eaedef3d7d',
        repeat('E', 200), FALSE);
\echo '↑ 期望：INSERT 0 1（成功，不被 22001 拒绝）'
SELECT length(error)                        AS error_len,
       error = repeat('E', 200)             AS error_intact,
       error                                AS error_raw
FROM eval_case_result WHERE trial_id = :trial_id AND case_id = 'D08';
\echo '↑ 期望：error_len = 200 且 error_intact = t（未截断、未 trim、未大小写归一、未改成枚举）'

\echo ''
\echo '########## 回滚 ##########'
ROLLBACK;

\echo '--- 回滚后确认什么都没留下（两列应为空）---'
SELECT to_regclass('eval_case_result') AS eval_case_result_after_rollback,
       to_regclass('eval_run')         AS eval_run_after_rollback;
