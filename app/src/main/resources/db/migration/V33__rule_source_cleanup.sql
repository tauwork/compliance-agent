-- 清理历史拆解遗留的孤儿出处（规则已删除但 rule_source 还在）。
DELETE FROM rule_source s
WHERE NOT EXISTS (SELECT 1 FROM rule r WHERE r.id = s.rule_id);

-- 规则删除时出处一起删除，避免后续再产生孤儿行。
ALTER TABLE rule_source
  ADD CONSTRAINT fk_rule_source_rule
  FOREIGN KEY (rule_id) REFERENCES rule (id) ON DELETE CASCADE;
