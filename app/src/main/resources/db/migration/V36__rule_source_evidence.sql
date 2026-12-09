-- 规则出处增加"模型引用原文"与"是否与条款一致"两列。
-- quote 仍是条款全文（用于展示与溯源）；evidence_quote 是模型给出的依据片段，便于发现引用错位。
ALTER TABLE rule_source ADD COLUMN IF NOT EXISTS evidence_quote TEXT;
ALTER TABLE rule_source ADD COLUMN IF NOT EXISTS evidence_matched BOOLEAN;

COMMENT ON COLUMN rule_source.evidence_quote IS '模型生成的原文依据片段（逐字摘自条款）';
COMMENT ON COLUMN rule_source.evidence_matched IS '依据片段是否能在所引条款原文中命中；false 表示引用可能错位';
