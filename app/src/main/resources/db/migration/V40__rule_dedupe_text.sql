-- dedupe_key 存完整 DSL（可能超过 128 字符），改为 TEXT。
ALTER TABLE rule ALTER COLUMN dedupe_key TYPE TEXT;
