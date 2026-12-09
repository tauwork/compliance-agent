-- Phase 2/3：语义 shadow、不可变 rule_version、意见单快照列。
-- 不修改 clause_item，不替换 ClauseItemService.split()。

CREATE TABLE document_role_shadow (
    id            BIGSERIAL PRIMARY KEY,
    run_id        BIGINT       NOT NULL REFERENCES document_parse_run (id) ON DELETE CASCADE,
    policy_id     BIGINT       NOT NULL,
    node_key      VARCHAR(320) NOT NULL,
    role          VARCHAR(32)  NOT NULL,
    role_reason   VARCHAR(400),
    inherited     BOOLEAN      NOT NULL DEFAULT false,
    norm_expected BOOLEAN      NOT NULL DEFAULT false,
    CONSTRAINT uk_document_role_shadow UNIQUE (run_id, node_key)
);

CREATE INDEX idx_document_role_shadow_policy
    ON document_role_shadow (policy_id, run_id);

CREATE TABLE document_norm_shadow (
    id                  BIGSERIAL PRIMARY KEY,
    run_id              BIGINT       NOT NULL REFERENCES document_parse_run (id) ON DELETE CASCADE,
    policy_id           BIGINT       NOT NULL,
    clause_id           BIGINT       NOT NULL,
    node_key            VARCHAR(320) NOT NULL,
    norm_key            VARCHAR(360) NOT NULL,
    seq                 INTEGER      NOT NULL,
    modality            VARCHAR(32)  NOT NULL,
    subject             VARCHAR(64),
    action              VARCHAR(200),
    object_text         VARCHAR(200),
    condition_text      TEXT,
    exception_text      TEXT,
    threshold_text      VARCHAR(64),
    evidence_text       TEXT         NOT NULL,
    evidence_char_start INTEGER      NOT NULL,
    evidence_char_end   INTEGER      NOT NULL,
    CONSTRAINT uk_document_norm_shadow UNIQUE (run_id, norm_key)
);

CREATE INDEX idx_document_norm_shadow_node
    ON document_norm_shadow (run_id, node_key);

COMMENT ON TABLE document_norm_shadow IS 'Phase 2 norm shadow。租赁规则候选只读这里，不写 clause_item，不喂 obligation。';

CREATE TABLE rule_version (
    id             BIGSERIAL PRIMARY KEY,
    rule_id        BIGINT       NOT NULL REFERENCES rule (id) ON DELETE CASCADE,
    version_no     INTEGER      NOT NULL,
    dsl            TEXT         NOT NULL,
    severity       VARCHAR(8),
    effective_from TIMESTAMP,
    effective_to   TIMESTAMP,
    status         VARCHAR(16)  NOT NULL,
    supersedes_id  BIGINT,
    created_at     TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT uk_rule_version UNIQUE (rule_id, version_no)
);

CREATE INDEX idx_rule_version_rule
    ON rule_version (rule_id, status);

COMMENT ON TABLE rule_version IS '不可变规则版本。有 active 行时执行读它；没有则回退 rule.dsl。本迁移不回填历史规则。';

ALTER TABLE precheck_opinion
    ADD COLUMN IF NOT EXISTS policy_ids TEXT,
    ADD COLUMN IF NOT EXISTS rule_version_ids TEXT,
    ADD COLUMN IF NOT EXISTS rule_set_version VARCHAR(64);
