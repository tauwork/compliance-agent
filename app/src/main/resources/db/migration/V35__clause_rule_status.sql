-- 条款级规则生成台账：每条条款一行，记录"生成了规则"或"为什么没生成"。
-- 与 rule 表解耦：没有规则不是规则的一种状态，避免污染规则生命周期与规则集统计。
CREATE TABLE IF NOT EXISTS clause_rule_status (
  id               BIGSERIAL PRIMARY KEY,
  policy_id        BIGINT      NOT NULL REFERENCES policy (id) ON DELETE CASCADE,
  clause_id        BIGINT      NOT NULL REFERENCES clause (id) ON DELETE CASCADE,
  clause_no        VARCHAR(32) NOT NULL,
  clause_title     VARCHAR(256),
  chapter_path     VARCHAR(512),
  domain           VARCHAR(32),
  clause_type      VARCHAR(32),
  outcome          VARCHAR(16) NOT NULL,          -- generated | gap
  reason_code      VARCHAR(32),                   -- definitional/procedure/aggregate/missing_field/invalid_dsl/system_error
  reason_detail    TEXT,
  missing_fields   TEXT,                          -- JSON 数组，如 ["lease_method"]
  attempted_dsl    TEXT,                          -- 被拦下的 DSL 原文，留痕
  disposition      VARCHAR(24) NOT NULL DEFAULT 'pending',
  disposition_note TEXT,
  prompt_version   VARCHAR(32),
  decided_by       VARCHAR(16),                   -- ai/human
  decided_at       TIMESTAMPTZ,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_clause_rule_status UNIQUE (policy_id, clause_id)
);

CREATE INDEX IF NOT EXISTS idx_clause_rule_status_policy_outcome
  ON clause_rule_status (policy_id, outcome);
CREATE INDEX IF NOT EXISTS idx_clause_rule_status_policy_reason
  ON clause_rule_status (policy_id, reason_code);

COMMENT ON TABLE clause_rule_status IS '政策条款级规则生成结果：已生成规则，或未生成的原因与缺失字段';
COMMENT ON COLUMN clause_rule_status.outcome IS 'generated=已生成规则；gap=未生成';
COMMENT ON COLUMN clause_rule_status.reason_code IS 'definitional=定义性/procedure=流程性/aggregate=需聚合/missing_field=缺字段/invalid_dsl=条件被拦/system_error=系统失败';
COMMENT ON COLUMN clause_rule_status.attempted_dsl IS '模型给出但未通过校验的 DSL，仅留痕，不参与判定';
