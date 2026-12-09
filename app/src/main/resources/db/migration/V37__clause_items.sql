-- 条内分项 + 项级规则台账 + 外部法律引用
-- 设计稿：docs/资产租赁规则拆解与判定-设计稿.md

CREATE TABLE IF NOT EXISTS clause_item (
  id           BIGSERIAL PRIMARY KEY,
  policy_id    BIGINT NOT NULL REFERENCES policy (id) ON DELETE CASCADE,
  clause_id    BIGINT NOT NULL REFERENCES clause (id) ON DELETE CASCADE,
  parent_id    BIGINT REFERENCES clause_item (id) ON DELETE CASCADE,
  item_key     VARCHAR(64)  NOT NULL,
  item_no      VARCHAR(32),
  seq          INT          NOT NULL,
  item_text    TEXT         NOT NULL,
  role         VARCHAR(16)  NOT NULL,
  role_reason  VARCHAR(128),
  page_no      INT,
  char_start   INT,
  char_end     INT,
  content_hash VARCHAR(64),
  status       VARCHAR(16)  NOT NULL DEFAULT 'active',
  created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
  CONSTRAINT uk_clause_item UNIQUE (clause_id, item_key)
);
CREATE INDEX IF NOT EXISTS idx_clause_item_policy ON clause_item (policy_id, clause_id);
CREATE INDEX IF NOT EXISTS idx_clause_item_role ON clause_item (policy_id, role);

ALTER TABLE rule
  ADD COLUMN IF NOT EXISTS item_id BIGINT,
  ADD COLUMN IF NOT EXISTS rule_kind VARCHAR(16) DEFAULT 'FACT',
  ADD COLUMN IF NOT EXISTS dedupe_key VARCHAR(128);

ALTER TABLE clause_rule_status
  ADD COLUMN IF NOT EXISTS item_id BIGINT REFERENCES clause_item (id) ON DELETE CASCADE,
  ADD COLUMN IF NOT EXISTS item_no VARCHAR(32),
  ADD COLUMN IF NOT EXISTS role VARCHAR(16);

-- 旧台账是条级的，重新分项后由拆解重建；调试阶段直接清空，避免唯一键冲突
TRUNCATE TABLE clause_rule_status;
ALTER TABLE clause_rule_status DROP CONSTRAINT IF EXISTS uk_clause_rule_status;
CREATE UNIQUE INDEX IF NOT EXISTS uk_clause_rule_status_item
  ON clause_rule_status (policy_id, clause_id, item_id);

CREATE TABLE IF NOT EXISTS external_law (
  id             BIGSERIAL PRIMARY KEY,
  name           VARCHAR(256) NOT NULL,
  short_name     VARCHAR(64),
  level          VARCHAR(32),      -- 法律/行政法规/地方性法规/规章/标准
  issuer         VARCHAR(128),
  effective_date DATE,
  repeal_date    DATE,
  status         VARCHAR(16) NOT NULL DEFAULT 'EFFECTIVE', -- EFFECTIVE/REPEALED/UNKNOWN
  replacement    VARCHAR(256),
  source         TEXT,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_external_law_name UNIQUE (name)
);

CREATE TABLE IF NOT EXISTS legal_reference (
  id             BIGSERIAL PRIMARY KEY,
  policy_id      BIGINT NOT NULL REFERENCES policy (id) ON DELETE CASCADE,
  clause_id      BIGINT NOT NULL REFERENCES clause (id) ON DELETE CASCADE,
  item_id        BIGINT REFERENCES clause_item (id) ON DELETE CASCADE,
  raw_text       TEXT,
  law_name       VARCHAR(256),
  law_article    VARCHAR(64),
  relation_type  VARCHAR(16) DEFAULT 'REFER', -- COMPLY/NOT_VIOLATE/APPLY/REFER
  status         VARCHAR(16) NOT NULL,        -- RESOLVED/UNRESOLVED/OUTDATED
  external_law_id BIGINT REFERENCES external_law (id),
  note           TEXT,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_legal_reference_policy ON legal_reference (policy_id, status);

INSERT INTO external_law (name, short_name, level, issuer, effective_date, repeal_date, status, replacement)
VALUES
  ('中华人民共和国合同法', '合同法', '法律', '全国人民代表大会', '1999-10-01', '2021-01-01',
   'REPEALED', '中华人民共和国民法典'),
  ('中华人民共和国民法典', '民法典', '法律', '全国人民代表大会', '2021-01-01', NULL,
   'EFFECTIVE', NULL),
  ('中华人民共和国民法典合同编', '民法典合同编', '法律', '全国人民代表大会', '2021-01-01', NULL,
   'EFFECTIVE', NULL),
  ('中华人民共和国城市房地产管理法', '城市房地产管理法', '法律', '全国人民代表大会常务委员会', '1995-01-01', NULL,
   'EFFECTIVE', NULL)
ON CONFLICT (name) DO NOTHING;

COMMENT ON TABLE clause_item IS '条内分项：款/项/句，带语义角色';
COMMENT ON TABLE legal_reference IS '条款中引用的外部法律/法规，默认不生成规则';
