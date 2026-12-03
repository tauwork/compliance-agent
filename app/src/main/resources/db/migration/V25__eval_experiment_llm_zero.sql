-- =====================================================================================
-- V25：eval_experiment.llm_provider_ids 的"明确零个 LLM"态
--
-- V21 的 ck_eval_exp_llms 只允许 NULL 或 cardinality >= 1，
-- 于是页面上"不勾任何 LLM"保存后会被归一成 NULL，运行时又回落到"全部启用 LLM"——
-- 用户以为只跑无 LLM 档，实际跑出了 LLM 档，基线完全不同。
--
-- 三态语义（本迁移只放宽约束，不改历史迁移）：
--   NULL      = 未指定，全部启用的 LLM（保持旧行为）
--   '{}'      = 明确零个 LLM，只跑 include_no_llm 控制的无 LLM 格
--   '{id,...}'= 指定 LLM（最多 64 个，防止误操作造出巨型网格）
-- =====================================================================================

ALTER TABLE eval_experiment
  DROP CONSTRAINT ck_eval_exp_llms;

ALTER TABLE eval_experiment
  ADD CONSTRAINT ck_eval_exp_llms CHECK (
    llm_provider_ids IS NULL
    OR (cardinality(llm_provider_ids) BETWEEN 0 AND 64)
  );

COMMENT ON COLUMN eval_experiment.llm_provider_ids IS $c$
LLM 维度三态（V25 起）：

  NULL      = 未指定，运行时展开为全部 enabled 且 model_type=LLM 的模型；
  '{}'      = 明确零个 LLM，LLM 轴为空，只有 include_no_llm=true 时才有 trial；
  '{id,...}'= 指定的 LLM 列表（最多 64 个），运行时按声明顺序去重展开。

不要再把空数组归一成 NULL：那会让"页面没勾任何 LLM"变成"跑全部 LLM"，
产出的是与用户预期完全不同的基线（无 LLM 档 vs LLM 档）。

注意 include_no_llm 是独立开关：本列为 '{}' 且 include_no_llm=false 时
网格为 0 个 trial，应用层必须拒绝建单/执行，不允许静默补一格。
$c$;
