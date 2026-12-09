-- clause_item.created_at 改为 timestamp（无时区），与 MyBatis 的 LocalDateTime 映射保持一致。
ALTER TABLE clause_item
  ALTER COLUMN created_at TYPE TIMESTAMP;
