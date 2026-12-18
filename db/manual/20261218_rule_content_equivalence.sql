-- 一次性本地迁移：合并判定的内容等价缓存表。不要放入 Flyway。
BEGIN;

CREATE TABLE IF NOT EXISTS rule_content_equivalence (
  id bigserial PRIMARY KEY,
  pair_key varchar(80) NOT NULL,
  material_name varchar(128) NOT NULL,
  content_a text NOT NULL,
  content_b text NOT NULL,
  verdict varchar(16) NOT NULL,
  rationale varchar(500),
  created_at timestamp without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uk_rule_content_equivalence_pair UNIQUE (pair_key)
);

COMMIT;
