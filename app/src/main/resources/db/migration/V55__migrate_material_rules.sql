-- ============================================================================
-- V55：存量材料规则迁移到 declaration_material 原语（B 批）
--
-- 按模式迁移，不按政策号/规则 id 写死：
--   1) published 且 dsl 引用「已停用 rule_field」的规则：
--        *_submitted 表单字段   → declaration_material submitted（value=extract_labels[0]）
--        其他已停用字段         → declaration_material stated（材料/内容优先取 label 前缀，
--                                 否则从规则名解析）
--      原规则置 enabled=false 存档（不删），新规则 code=原code||'M'，rule_source 随迁。
--   2) draft 中 op=must_state 的条件 → declaration_material stated（value=原field，content=原value），
--      rule_kind 统一 FACT（走解释器行数据匹配，不再走内容核查链）。
-- ============================================================================

DO $$
DECLARE
  r          RECORD;
  rf         RECORD;
  cond       jsonb;
  new_conds  jsonb;
  changed    boolean;
  material   text;
  content    text;
  new_id     bigint;
BEGIN
  -- ---------------------------------------------------------------- 1) published 重写
  FOR r IN
    SELECT ru.*
    FROM rule ru
    WHERE ru.status = 'published'
      AND ru.enabled
      AND ru.scenario = 'lease'
      AND EXISTS (
        SELECT 1
        FROM jsonb_array_elements(ru.dsl::jsonb) c
        JOIN rule_field f ON f.scenario = 'lease' AND NOT f.enabled AND f.name = c->>'field'
      )
  LOOP
    new_conds := '[]'::jsonb;
    changed := false;
    FOR cond IN
      SELECT c FROM jsonb_array_elements(r.dsl::jsonb) WITH ORDINALITY AS t(c, ord) ORDER BY ord
    LOOP
      IF EXISTS (SELECT 1 FROM rule_field f
                 WHERE f.scenario = 'lease' AND NOT f.enabled AND f.name = cond->>'field') THEN
        changed := true;
        SELECT * INTO rf FROM rule_field f
         WHERE f.scenario = 'lease' AND NOT f.enabled AND f.name = cond->>'field'
         LIMIT 1;
        IF rf.name LIKE '%\_submitted' AND rf.extract_labels IS NOT NULL THEN
          -- 提交性：材料名 = extract_labels[0]（与存量回填脚本同一来源）
          new_conds := new_conds || jsonb_build_object(
            'field', 'declaration_material', 'op', 'submitted',
            'value', rf.extract_labels::jsonb ->> 0);
        ELSE
          -- 内容性：材料名优先取 label 前缀匹配已登记材料名，否则从规则名解析
          material := NULL;
          content := NULL;
          FOR material IN
            SELECT DISTINCT extract_labels::jsonb ->> 0
            FROM rule_field
            WHERE scenario = 'lease' AND name LIKE '%\_submitted' AND extract_labels IS NOT NULL
          LOOP
            IF rf.label LIKE material || '-%' THEN
              content := substring(rf.label from length(material) + 2);
              EXIT;
            END IF;
          END LOOP;
          IF content IS NULL THEN
            material := regexp_replace(r.name, '(缺少|未载明|未写明|未提交|未附|未提供).*$', '');
            content := CASE WHEN r.name ~ '[:：]'
                            THEN regexp_replace(r.name, '^.*[:：]', '')
                            ELSE regexp_replace(coalesce(rf.label, ''), '^.*-', '')
                       END;
          END IF;
          new_conds := new_conds || jsonb_build_object(
            'field', 'declaration_material', 'op', 'stated',
            'value', material, 'content', content);
        END IF;
      ELSE
        -- 条件字段（如 lease_method）原样保留
        new_conds := new_conds || cond;
      END IF;
    END LOOP;

    IF changed THEN
      INSERT INTO rule (code, name, severity, dsl, clause_ref, clause_id, item_id, set_id,
                        scenario, rule_kind, dedupe_key, status, enabled, version, created_at, updated_at)
      VALUES (r.code || 'M', r.name, r.severity, new_conds::text, r.clause_ref, r.clause_id,
              r.item_id, r.set_id, r.scenario, 'FACT', NULL, 'published', true, 1, now(), now())
      RETURNING id INTO new_id;

      INSERT INTO rule_source (rule_id, policy_id, policy_title, clause_id, clause_key, clause_no,
                               chapter_path, domain, page_no, line_no, char_start, char_end, quote,
                               source_file_id, content_hash, generation_mode, prompt_version,
                               evidence_quote, evidence_matched)
      SELECT new_id, policy_id, policy_title, clause_id, clause_key, clause_no, chapter_path,
             domain, page_no, line_no, char_start, char_end, quote, source_file_id, content_hash,
             generation_mode, prompt_version, evidence_quote, evidence_matched
      FROM rule_source WHERE rule_id = r.id;

      UPDATE rule SET enabled = false, updated_at = now() WHERE id = r.id;
      RAISE NOTICE 'migrated % -> % (%)', r.code, r.code || 'M', new_conds::text;
    END IF;
  END LOOP;

  -- ---------------------------------------------------------------- 2) must_state 草稿重表达
  FOR r IN
    SELECT * FROM rule
    WHERE status = 'draft' AND dsl LIKE '%must_state%'
  LOOP
    new_conds := '[]'::jsonb;
    changed := false;
    FOR cond IN SELECT jsonb_array_elements(r.dsl::jsonb) LOOP
      IF cond ->> 'op' = 'must_state' AND coalesce(cond ->> 'value', '') <> '' THEN
        changed := true;
        new_conds := new_conds || jsonb_build_object(
          'field', 'declaration_material', 'op', 'stated',
          'value', cond ->> 'field',    -- 材料名 = 原 field（招租方案/租赁合同）
          'content', cond ->> 'value'); -- 内容 = 原 value
      ELSIF coalesce(cond ->> 'value', '') <> '' OR cond ->> 'op' <> 'must_state' THEN
        new_conds := new_conds || cond;
      END IF;
    END LOOP;
    IF changed THEN
      UPDATE rule
      SET dsl = new_conds::text, rule_kind = 'FACT', version = version + 1, updated_at = now()
      WHERE id = r.id;
      RAISE NOTICE 're-expressed draft % (must_state -> stated)', r.code;
    END IF;
  END LOOP;
END $$;
