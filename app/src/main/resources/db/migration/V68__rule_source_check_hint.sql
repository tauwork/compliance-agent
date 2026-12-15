-- 放宽型但书分档规则的人工核查提示：命中时提示核查承租方是否属于例外条款情形。
-- 只落 rule_source（生成出处），不落 rule 表。
ALTER TABLE rule_source ADD COLUMN IF NOT EXISTS check_hint text;
