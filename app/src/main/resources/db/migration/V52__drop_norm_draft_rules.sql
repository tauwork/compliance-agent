-- BUG-01：废弃 N 管线（切粗管线）规则写出后，清理存量 N 前缀草稿规则。
-- N 前缀规则由 LeaseDocumentCutter 生成，绕过 dslRejectReason 校验，与 LLM 拆解管线（D 前缀）产生同义重复。
-- 仅删除 draft 状态的 N 前缀规则，不动 published/rejected。

DELETE FROM rule_source
WHERE rule_id IN (SELECT id FROM rule WHERE code LIKE 'N%' AND status = 'draft');

DELETE FROM rule WHERE code LIKE 'N%' AND status = 'draft';
