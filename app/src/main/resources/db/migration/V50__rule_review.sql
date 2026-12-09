-- 规则审核待办，以及一条规则的并列依据。已发布规则仍是预审来源。

CREATE TABLE rule_basis (
    id         BIGSERIAL PRIMARY KEY,
    rule_id    BIGINT      NOT NULL,
    policy_id  BIGINT,
    clause_id  BIGINT,
    item_id    BIGINT,
    clause_no  VARCHAR(64),
    created_at TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_rule_basis UNIQUE (rule_id, item_id)
);

CREATE TABLE rule_review (
    id                 BIGSERIAL PRIMARY KEY,
    fingerprint        VARCHAR(80)  NOT NULL,
    decision_type      VARCHAR(32)  NOT NULL,
    status             VARCHAR(16)  NOT NULL,
    resolution         VARCHAR(32),
    scenario           VARCHAR(32),
    scope_label        VARCHAR(128),
    policy_id          BIGINT,
    published_rule_id  BIGINT,
    draft_rule_id      BIGINT,
    other_rule_id      BIGINT,
    item_id            BIGINT,
    other_item_id      BIGINT,
    clause_id          BIGINT,
    clause_no          VARCHAR(64),
    item_text          TEXT,
    proposed_dsl       TEXT,
    proposed_name      VARCHAR(255),
    proposed_severity  VARCHAR(16),
    detail             VARCHAR(500),
    created_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    resolved_at        TIMESTAMP,
    CONSTRAINT uk_rule_review_fp UNIQUE (fingerprint)
);

CREATE INDEX idx_rule_review_pending ON rule_review (status, policy_id);
