-- =====================================================================================
-- V24：eval_case_result 的判分产出快照（只增列，不改列）
--
-- 为什么不动 V21 的指标列：EvalRunService.resultDigest()（L568-594）逐列读取
-- recall_any / recall_all / top1_hit / zero_sources / forbidden_hits / polluted /
-- refusal / failure_reason，改列语义会让历史 run 的 result_digest 失去可比性。
--
-- 这一版只加列，全部 nullable —— 旧行不需要回填，因此不需要 V23 那种空表 guard。
-- 判分器 CaseJudge.judge() 的完整产出另存 verdict JSONB，让报告脱离代码库也能读对；
-- 但"读得对"的前提是：判分永远只从 eval_run.golden_snapshot -> 'text' 取 golden，
-- 绝不读文件系统（V23 列注释的铁律，此处再钉一次）。
-- =====================================================================================


ALTER TABLE eval_case_result
  -- 判分输入摘要：canonicalJson(ScoringInput) 的 sha256，用于证明"这一行是按哪份输入判的"。
  ADD COLUMN answer_scoring_input_digest CHAR(64),
  -- 判分器版本。升级判分口径必须换版本，否则两个版本的结论无法分辨。
  ADD COLUMN score_version VARCHAR(32),
  -- 完整 CaseVerdict 序列化快照。判分-only-from-snapshot：只从本列 + eval_run.golden_snapshot 重判。
  ADD COLUMN verdict JSONB,
  -- top1 = sources[0].clauseNo，由 CaseJudge 从来源数组推导，不是采集侧传入。
  ADD COLUMN top1 VARCHAR(64),
  -- 排序质量：与 V21 的 top1_hit 不同，hit_at_k 是「任一必中组在 top-k 内命中」。
  ADD COLUMN hit_at_1 BOOLEAN,
  ADD COLUMN hit_at_3 BOOLEAN,
  ADD COLUMN hit_at_5 BOOLEAN,
  ADD COLUMN mrr_at_5 DOUBLE PRECISION,
  ADD COLUMN ndcg_at_5 DOUBLE PRECISION,
  -- 前置未满足时保留"原本观察到的失败原因"，便于区分 not_verified 与真实零召回。
  ADD COLUMN observed_failure_reason VARCHAR(255),
  ADD COLUMN failure_secondary JSONB,
  -- 与 V21 的 polluted / forbidden_hits 是同一判定的两种视图：
  -- bool/int 为 resultDigest 保留原语义，明细用于审计与报告。
  ADD COLUMN polluted_detail JSONB,
  ADD COLUMN forbidden_hits_detail JSONB;


-- ---------- 列注释：把不变量写死在库里 ----------

COMMENT ON COLUMN eval_case_result.verdict IS $c$
CaseJudge.judge(ScoringInput) 的完整产出快照（JSONB，键名与 Java record 组件一致）。

判分-only-from-snapshot：重判/对账只允许读本列 + eval_run.golden_snapshot->>'text'，
不得读文件系统里的 golden，也不得读已落库的指标列反推。
V21 的指标列（recall_any/recall_all/top1_hit/zero_sources/forbidden_hits/polluted/
refusal/failure_reason）仍是 resultDigest 的唯一输入，语义不变；本列是新增的审计视图。
$c$;

COMMENT ON COLUMN eval_case_result.answer_scoring_input_digest IS $c$
判分输入摘要：sha256(canonicalJson(ScoringInput))，小写 hex。
与 answer_sha256 不是一回事：后者只校验 answer_full 的字节完整性，
本列校验"golden 用例 + 观测 + 全部 attempt"这一整份输入，用于证明判分没有被换输入重跑。
$c$;

COMMENT ON COLUMN eval_case_result.score_version IS $c$
判分器版本（如 java-casejudge-1.0）。判分口径升级必须换版本；同一 run 内所有行应一致。
$c$;

COMMENT ON COLUMN eval_case_result.top1 IS $c$
sources[0].clauseNo，CaseJudge 从来源数组第 0 位派生；采集侧不得自行传入。
注意与 V21 的 top1_hit 区分：本列是"第 1 位是哪一条"，top1_hit 是"第 1 位是否命中必中组"。
$c$;

COMMENT ON COLUMN eval_case_result.hit_at_1 IS $c$
任一必中组（含 alt）的首次命中位次 <= 1。null = 本题无必中组（分母 0），不是 false。
$c$;

COMMENT ON COLUMN eval_case_result.hit_at_3 IS $c$
任一必中组（含 alt）的首次命中位次 <= 3。null = 本题无必中组（分母 0），不是 false。
$c$;

COMMENT ON COLUMN eval_case_result.hit_at_5 IS $c$
任一必中组（含 alt）的首次命中位次 <= 5。null = 本题无必中组（分母 0），不是 false。
$c$;

COMMENT ON COLUMN eval_case_result.mrr_at_5 IS $c$
1 / 首个命中组的最小位次（位次 > 5 记 0）。null = 本题无必中组，不是 0。
$c$;

COMMENT ON COLUMN eval_case_result.ndcg_at_5 IS $c$
二值相关度的 nDCG@5，IDCG 按必中组数截到 5。null = 本题无必中组，不是 0。
$c$;

COMMENT ON COLUMN eval_case_result.observed_failure_reason IS $c$
前置条件未满足（failure_reason 被覆写为 not_verified）之前观察到的失败原因。
没有前置覆写时为空。null ≠ 空串：前者说明这次判定没有被覆写。
$c$;

COMMENT ON COLUMN eval_case_result.failure_secondary IS $c$
失败副标签数组（如 partial_recall + top1_wrong）。主标签仍是 V21 的 failure_reason。
$c$;

COMMENT ON COLUMN eval_case_result.polluted_detail IS $c$
跨域污染的政策标题明细（ CaseVerdict.polluted 原样）。
与 V21 的 polluted BOOLEAN 是同一判定的两种视图：
  bool = !detail.isEmpty()，为 resultDigest 保留；明细用于审计与报告，不得回写 bool。
$c$;

COMMENT ON COLUMN eval_case_result.forbidden_hits_detail IS $c$
精确禁入条款命中明细（CaseVerdict.forbiddenHits 原样，形如 "政策·条款"）。
与 V21 的 forbidden_hits INT 是同一判定的两种视图：
  int = detail.size()，为 resultDigest 保留；明细用于审计与报告，不得回写 int。
$c$;
