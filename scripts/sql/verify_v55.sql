-- ============================================================================
-- verify_v55：V55 迁移 + declaration_material 回填的对账脚本（人工执行）
-- 前置：V54/V55 已应用，scripts/sql/backfill_declaration_material.sql 已执行。
-- 全部对照均为数据级（规则名/材料名/列名来自 rule_field 与规则 dsl），不依赖政策号。
-- 执行：docker exec -i pcm-postgres psql -U pcm -d pcm < scripts/sql/verify_v55.sql
-- ============================================================================

\echo '== 1. published+enabled 规则不得再引用已停用字段（应为 0） =='
SELECT count(*) AS offenders FROM rule r
WHERE r.status = 'published' AND r.enabled
  AND EXISTS (SELECT 1 FROM jsonb_array_elements(r.dsl::jsonb) c
              JOIN rule_field f ON f.scenario = r.scenario AND NOT f.enabled AND f.name = c->>'field');

\echo '== 2. must_state 残留（应为 0） =='
SELECT count(*) AS leftovers FROM rule WHERE dsl LIKE '%must_state%';

\echo '== 3. M 规则数量与 rule_source 随迁（两数应相等） =='
SELECT (SELECT count(*) FROM rule WHERE code LIKE '%M' AND status = 'published' AND enabled) AS m_rules,
       (SELECT count(*) FROM rule_source s JOIN rule r ON r.id = s.rule_id
         WHERE r.code LIKE '%M' AND r.status = 'published' AND r.enabled) AS m_sources;

\echo '== 4. 迁移后的材料模板（published declaration_material 聚合口径） =='
SELECT c->>'value' AS material_name,
       count(*) FILTER (WHERE c->>'op' = 'submitted') AS submitted_conds,
       count(*) FILTER (WHERE c->>'op' = 'stated')    AS stated_conds
FROM rule r, jsonb_array_elements(r.dsl::jsonb) c
WHERE r.status = 'published' AND r.enabled
  AND c->>'field' = 'declaration_material'
GROUP BY 1 ORDER BY 1;

\echo '== 5. 提交状态对照：legacy 列 vs 行数据（mismatch 应为 0；row_missing 为缺行，属 fail-closed 差异，需为零或给出说明） =='
DO $$
DECLARE
  rf       RECORD;
  mism     int;
  miss     int;
BEGIN
  FOR rf IN SELECT name, extract_labels, form_field FROM rule_field
            WHERE scenario = 'lease' AND name LIKE '%\_submitted'
              AND extract_labels IS NOT NULL AND form_field IS NOT NULL
  LOOP
    EXECUTE format(
      'SELECT count(*) FILTER (WHERE l.%I IS DISTINCT FROM m.submitted),
              count(*) FILTER (WHERE m.id IS NULL)
       FROM lease_declaration l
       LEFT JOIN declaration_material m
         ON m.declaration_id = l.id AND m.decl_kind = %L AND m.material_name = %L',
      lower(regexp_replace(rf.form_field, '([A-Z])', '_\1', 'g')),
      'lease', rf.extract_labels::jsonb->>0)
    INTO mism, miss;
    RAISE NOTICE '% (材料=%) mismatch=% row_missing=%', rf.name, rf.extract_labels::jsonb->>0, mism, miss;
  END LOOP;
END $$;

\echo '== 6. 内容勾选对照：legacy 三态 JSON vs 行 contents present（仅在 legacy 有 FOUND/MISSING 结论处比较） =='
DO $$
DECLARE
  rf        RECORD;
  mrow      RECORD;
  legacy    text;
  present   text;
  total     int := 0;
  mism      int := 0;
BEGIN
  FOR rf IN SELECT name, label, extract_labels, form_field FROM rule_field
            WHERE scenario = 'lease' AND name LIKE 'material\_plan\_%'
              AND name <> 'material_plan_submitted' AND label IS NOT NULL
  LOOP
    FOR mrow IN
      SELECT d.id, d.contents_json, d.material_name
      FROM declaration_material d
      WHERE d.decl_kind = 'lease'
        AND d.material_name = regexp_replace(rf.label, '-[^-]+$', '')
      LOOP
      legacy := NULL; present := NULL;
      EXECUTE format('SELECT NULLIF(material_plan_json, '''')::jsonb ->> %L FROM lease_declaration WHERE id = $1', rf.name)
        INTO legacy USING mrow.id;
      present := COALESCE((
        SELECT e->>'present' FROM jsonb_array_elements(COALESCE(mrow.contents_json, '[]')::jsonb) e
        WHERE e->>'content' = regexp_replace(rf.label, '^' || mrow.material_name || '-+', '')
        LIMIT 1), 'null');
      IF upper(coalesce(legacy, '')) IN ('FOUND', 'MISSING') THEN
        total := total + 1;
        IF (legacy = 'FOUND') <> (present = 'true') THEN
          mism := mism + 1;
          RAISE WARNING 'content mismatch declaration=% field=% legacy=% present=%',
            mrow.id, rf.name, legacy, present;
        END IF;
      END IF;
    END LOOP;
  END LOOP;
  RAISE NOTICE 'content cells checked=% mismatches=%', total, mism;
END $$;

\echo '== 7. 行数据完整性：重复行、孤儿行（不在 published 模板内的材料名） =='
SELECT
  (SELECT count(*) FROM (SELECT declaration_id, material_name FROM declaration_material
    GROUP BY declaration_id, material_name HAVING count(*) > 1) t) AS dup_groups,
  (SELECT count(*) FROM declaration_material m
    WHERE m.material_name NOT IN (
      SELECT DISTINCT c->>'value' FROM rule r, jsonb_array_elements(r.dsl::jsonb) c
      WHERE r.status='published' AND r.enabled AND c->>'field' = 'declaration_material')) AS orphan_rows;
