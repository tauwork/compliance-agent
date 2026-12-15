-- 例外关联改写（DecomposeService.authorizeExceptionRules）产生的人工核查提示，
-- 随 update 类评审待办携带（草稿不落 rule 行，check_hint 无法经 rule_source 草稿链路留存）；
-- 评审 replace 时由 RuleReviewService 写入已发布规则的 rule_source.check_hint，
-- 决策视图命中行据此透出 checkHint（DecisionViewAssembler 既有逻辑）。
ALTER TABLE rule_review ADD COLUMN IF NOT EXISTS check_hint TEXT;
COMMENT ON COLUMN rule_review.check_hint IS 'update 待办携带的人工核查提示，replace 时写入 rule_source.check_hint';
