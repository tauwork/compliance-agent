-- ============================================================================
-- declaration_material 存量回填（lease 申报单，一次性脚本，逐环境人工执行）
--
-- 数据驱动，零硬编码材料名/内容名：
--   材料行   = rule_field (scenario='lease', name LIKE '%_submitted', extract_labels 非空)
--              legacy JSON key = 去掉 _submitted 后缀的 rule_field.name（如 material_plan）
--   材料名   = rule_field.extract_labels::jsonb->>0
--   submitted= 优先取申报表单列（rule_field.form_field 转 snake_case 对应列），
--              列为 NULL 时回退 material_checklist_json 的三态（SUBMITTED/NOT_SUBMITTED/其它=NULL）
--   contents = 同前缀的其余 rule_field（label 去掉 "材料名-" 前缀），
--              present 取 material_plan_json 三态（FOUND/MISSING/其它=NULL）
--
-- 执行：docker exec -i pcm-postgres psql -U pcm -d pcm < scripts/sql/backfill_declaration_material.sql
-- 幂等：UNIQUE(declaration_id, material_name) ON CONFLICT DO NOTHING。
-- ============================================================================

DO $$
DECLARE
  decl        RECORD;
  rf          RECORD;
  rf2         RECORD;
  legacy_key  text;
  material    text;
  col         text;
  col_val     boolean;
  json_status text;
  submitted   boolean;
  contents    jsonb;
  present     boolean;
  item        jsonb;
  json_status2 text;
  inserted    int := 0;
BEGIN
  FOR decl IN
    SELECT id, material_checklist_json, material_plan_json
    FROM lease_declaration
  LOOP
    DECLARE
      checklist jsonb := NULLIF(decl.material_checklist_json, '')::jsonb;
      plan_json jsonb := NULLIF(decl.material_plan_json, '')::jsonb;
    BEGIN
      FOR rf IN
        -- 注意：不过滤 enabled——V54 已登记性停用这些字段，但它们仍是 legacy 数据的映射源
        SELECT name, extract_labels, form_field
        FROM rule_field
        WHERE scenario = 'lease'
          AND name LIKE '%\_submitted'
          AND extract_labels IS NOT NULL
          AND form_field IS NOT NULL
      LOOP
        legacy_key := regexp_replace(rf.name, '_submitted$', '');
        -- checklist 为 NULL 的申报单不跳过：表单列可能仍携带显式提交状态
        CONTINUE WHEN checklist IS NOT NULL AND NOT (checklist ? legacy_key);

        material := rf.extract_labels::jsonb->>0;
        CONTINUE WHEN COALESCE(material, '') = '';

        -- 提交状态：表单列优先（显式值优先，与 applyPlanItems 口径一致），JSON 三态兜底
        col := lower(regexp_replace(rf.form_field, '([A-Z])', '_\1', 'g'));
        EXECUTE format('SELECT %I FROM lease_declaration WHERE id = $1', col)
          INTO col_val USING decl.id;
        json_status := upper(coalesce(checklist ->> legacy_key, ''));
        submitted := CASE
          WHEN col_val IS NOT NULL THEN col_val
          WHEN json_status = 'SUBMITTED' THEN true
          WHEN json_status = 'NOT_SUBMITTED' THEN false
          ELSE NULL
        END;

        -- 内容要求：同前缀其余 rule_field（同样不过滤 enabled），label 去掉「材料名-」前缀
        contents := '[]'::jsonb;
        FOR rf2 IN
          SELECT name, label
          FROM rule_field
          WHERE scenario = 'lease'
            AND name <> rf.name
            -- 同前缀：去掉 _submitted 后的前缀，下划线转义防止 LIKE 通配符过匹配
            AND name LIKE replace(regexp_replace(rf.name, '_submitted$', ''), '_', '\_') || '\_%'
            AND label IS NOT NULL
          ORDER BY id
        LOOP
          json_status2 := upper(coalesce(plan_json ->> rf2.name, ''));
          present := CASE
            WHEN json_status2 = 'FOUND' THEN true
            WHEN json_status2 = 'MISSING' THEN false
            ELSE NULL
          END;
          item := jsonb_build_object(
            'content', regexp_replace(rf2.label, '^' || material || '-+', ''),
            'present', present,
            'note', '');
          contents := contents || to_jsonb(item);
        END LOOP;

        -- 无任何信息（submitted 与全部 contents present 均为 NULL，如整单 UNKNOWN）不生成空行
        CONTINUE WHEN submitted IS NULL
          AND NOT EXISTS (SELECT 1 FROM jsonb_array_elements(contents) e
                          WHERE e->>'present' IN ('true', 'false'));

        INSERT INTO declaration_material
          (declaration_id, decl_kind, material_name, required, submitted, contents_json, note, created_at)
        VALUES (decl.id, 'lease', material, true, submitted, contents::text, '存量回填（legacy checklist/字段）', now())
        ON CONFLICT (declaration_id, material_name) DO NOTHING;
        inserted := inserted + 1;
      END LOOP;
    END;
  END LOOP;
  RAISE NOTICE 'backfill done: % rows inserted', inserted;
END $$;

-- ----------------------------------------------------------------------------
-- verify：回填对账
-- ----------------------------------------------------------------------------
\echo '== 1. 回填行概览（按材料名/提交状态） =='
SELECT material_name, submitted, count(*)
FROM declaration_material WHERE decl_kind = 'lease'
GROUP BY material_name, submitted ORDER BY material_name, submitted;

\echo '== 2. 带 contents 的行样例（最多 5 条） =='
SELECT declaration_id, material_name, submitted, left(contents_json, 160) AS contents
FROM declaration_material WHERE decl_kind = 'lease' AND contents_json IS NOT NULL
LIMIT 5;

\echo '== 3. 出租方案行的内容勾选分布（应与 material_plan_json 三态一致） =='
SELECT d.submitted AS row_submitted, c->>'present' AS content_present, count(*)
FROM declaration_material d
LEFT JOIN LATERAL jsonb_array_elements(COALESCE(d.contents_json, '[]')::jsonb) c ON true
WHERE d.decl_kind = 'lease' AND d.material_name = '出租方案'
GROUP BY 1, 2 ORDER BY 1, 2;

\echo '== 4. 残留 legacy key 对账：checklist 有非 UNKNOWN 状态键但没有生成任何行的申报单 =='
SELECT l.id, l.material_checklist_json
FROM lease_declaration l
WHERE l.material_checklist_json IS NOT NULL AND l.material_checklist_json <> ''
  AND EXISTS (
    SELECT 1 FROM jsonb_each_text(l.material_checklist_json::jsonb) e(key, value)
    WHERE key LIKE 'material_%' AND upper(value) IN ('SUBMITTED', 'NOT_SUBMITTED'))
  AND NOT EXISTS (SELECT 1 FROM declaration_material m WHERE m.declaration_id = l.id AND m.decl_kind = 'lease')
LIMIT 10;

\echo '== 5. 重复行检查（应为 0） =='
SELECT count(*) AS dup_groups FROM (
  SELECT declaration_id, material_name FROM declaration_material
  GROUP BY declaration_id, material_name HAVING count(*) > 1
) t;
