-- 一次性本地迁移：规则命中效果与审核结论色解耦。不要放入 Flyway。
BEGIN;

-- rule：黄 或 带核查提示 → 命中后需人工复核；其余为确定违规
ALTER TABLE rule ADD COLUMN review_required boolean NOT NULL DEFAULT false;
UPDATE rule r SET review_required = true
WHERE r.severity = '黄'
   OR EXISTS (
     SELECT 1 FROM rule_source s
     WHERE s.rule_id = r.id AND s.check_hint IS NOT NULL AND btrim(s.check_hint) <> ''
   );
ALTER TABLE rule DROP COLUMN severity;

-- rule_version
ALTER TABLE rule_version ADD COLUMN review_required boolean;
UPDATE rule_version SET review_required = (severity = '黄');
ALTER TABLE rule_version DROP COLUMN severity;

-- rule_review
ALTER TABLE rule_review ADD COLUMN proposed_review_required boolean;
UPDATE rule_review SET proposed_review_required =
  CASE
    WHEN proposed_severity = '黄' THEN true
    WHEN proposed_severity = '红' THEN false
    ELSE NULL
  END;
ALTER TABLE rule_review DROP COLUMN proposed_severity;

-- merge_key 派生值同步（当前库中 merge_key 全为空，此语句幂等兜底）
UPDATE rule SET merge_key = replace(replace(merge_key, 'SEV=RED', 'REVIEW=0'), 'SEV=YELLOW', 'REVIEW=1')
WHERE merge_key IS NOT NULL;

COMMIT;
