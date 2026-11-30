-- M5：预审意见单按场景隔离。三张申报表各自自增，declaration_id 会撞号，
-- 查询意见单必须带 scenario，否则担保/租赁会读到资产处置的意见。
ALTER TABLE precheck_opinion
  ADD COLUMN scenario VARCHAR(16) NOT NULL DEFAULT 'asset';

-- 历史数据没有场景列。命中码能区分的回填；空命中（通过）无法区分，保持 asset。
-- hits 在 PG 侧是 TEXT，这里显式转 jsonb 后按数组元素匹配。
UPDATE precheck_opinion SET scenario = 'guarantee'
  WHERE EXISTS (
    SELECT 1 FROM jsonb_array_elements(hits::jsonb) e
    WHERE e->>'code' LIKE 'G%'
  );
UPDATE precheck_opinion SET scenario = 'lease'
  WHERE EXISTS (
    SELECT 1 FROM jsonb_array_elements(hits::jsonb) e
    WHERE e->>'code' LIKE 'L%'
  );

CREATE INDEX idx_precheck_opinion_scenario_decl ON precheck_opinion (scenario, declaration_id);
