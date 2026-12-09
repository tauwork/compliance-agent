-- Phase 1 条内结构 shadow 表。
--
-- 只存 shadow 解析结果，不替代 clause_item，不影响生产预审。
-- 每跑一次解析写一条 document_parse_run；节点/边挂在 run 下，可对比历史。

CREATE TABLE document_parse_run (
    id              BIGSERIAL PRIMARY KEY,
    policy_id       BIGINT       NOT NULL REFERENCES policy (id) ON DELETE CASCADE,
    parser_version  VARCHAR(32)  NOT NULL,
    profile_code    VARCHAR(64)  NOT NULL,
    clause_count    INTEGER      NOT NULL DEFAULT 0,
    node_count      INTEGER      NOT NULL DEFAULT 0,
    edge_count      INTEGER      NOT NULL DEFAULT 0,
    fragment_nodes  INTEGER      NOT NULL DEFAULT 0,
    empty_nodes     INTEGER      NOT NULL DEFAULT 0,
    numbering_errors INTEGER     NOT NULL DEFAULT 0,
    created_at      TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX idx_document_parse_run_policy
    ON document_parse_run (policy_id, created_at DESC);

CREATE TABLE document_node_shadow (
    id          BIGSERIAL PRIMARY KEY,
    run_id      BIGINT       NOT NULL REFERENCES document_parse_run (id) ON DELETE CASCADE,
    policy_id   BIGINT       NOT NULL,
    clause_id   BIGINT       NOT NULL REFERENCES clause (id) ON DELETE CASCADE,
    clause_key  VARCHAR(160) NOT NULL,
    node_key    VARCHAR(320) NOT NULL,
    parent_key  VARCHAR(320),
    node_type   VARCHAR(16)  NOT NULL,
    level       INTEGER      NOT NULL,
    marker      VARCHAR(32),
    marker_seq  INTEGER,
    seq         INTEGER      NOT NULL,
    char_start  INTEGER      NOT NULL,
    char_end    INTEGER      NOT NULL,
    text        TEXT         NOT NULL,
    CONSTRAINT uk_document_node_shadow UNIQUE (run_id, node_key)
);

CREATE INDEX idx_document_node_shadow_clause
    ON document_node_shadow (run_id, clause_id);

CREATE INDEX idx_document_node_shadow_policy
    ON document_node_shadow (policy_id, clause_id);

CREATE TABLE document_edge_shadow (
    id              BIGSERIAL PRIMARY KEY,
    run_id          BIGINT       NOT NULL REFERENCES document_parse_run (id) ON DELETE CASCADE,
    policy_id       BIGINT       NOT NULL,
    clause_id       BIGINT       NOT NULL REFERENCES clause (id) ON DELETE CASCADE,
    from_node_key   VARCHAR(320) NOT NULL,
    edge_type       VARCHAR(16)  NOT NULL,
    target_text     VARCHAR(128),
    from_char_start INTEGER      NOT NULL,
    from_char_end   INTEGER      NOT NULL,
    to_node_key     VARCHAR(320),
    status          VARCHAR(16)  NOT NULL
);

CREATE INDEX idx_document_edge_shadow_node
    ON document_edge_shadow (run_id, from_node_key);
