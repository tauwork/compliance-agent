-- =====================================================================================
-- V23：eval_case_result 的判分输入字段 + eval_run 的 golden 快照
--
-- 为什么不改 V21：V21 已在部分库 apply，改历史迁移会让 Flyway checksum 校验失败；
-- 且"为什么加这三列"的审计痕迹会埋进历史文件里。
--
-- 这一版的核心结论只有一句：
--   **截断不能靠"看指标有没有变差"发现。**
-- 实测把某题答案从 8517 字符截到 8192 后，field_accuracy 1.0→0.0（变差会报警），
-- 但 citation_precision 0.5→**0.667**、cases_with_invalid_citation 2→**1**（往好里走）。
-- 也就是说"指标没退"恰恰可能是"输入被削过"造成的假象。
-- 所以全文必须入库，并且完整性由 DB 约束保证，而不是靠代码承诺。
-- =====================================================================================


-- ---------- 0. 前置：两张表必须为空 ----------
-- V23 新增的 question / answer_full / golden_snapshot 都是 NOT NULL，
-- 而 V21 时代根本没采集它们 —— 没有任何合法值可以回填历史行。
-- 与其让 PostgreSQL 抛出 "column contains null values"，不如在这里给出可操作的错误。
DO $$
DECLARE
  cr_rows  BIGINT;
  run_rows BIGINT;
BEGIN
  SELECT count(*) INTO cr_rows  FROM eval_case_result;
  SELECT count(*) INTO run_rows FROM eval_run;
  IF cr_rows > 0 OR run_rows > 0 THEN
    RAISE EXCEPTION USING
      MESSAGE = format('V23 需要 eval_case_result / eval_run 为空表，实际 %s / %s 行',
                       cr_rows, run_rows),
      HINT = '新增列为 NOT NULL 且无回填来源（V21 未采集全文/题目/golden 快照）。'
             '请先导出归档，确认这些行不可复现后再 TRUNCATE eval_case_result, eval_run CASCADE 重跑本迁移。';
  END IF;
END $$;


-- ---------- 1. eval_case_result：判分的三个输入/归因字段 ----------
ALTER TABLE eval_case_result
  -- 判分的唯一答案输入：全文，不截断。
  ADD COLUMN answer_full  TEXT        NOT NULL,
  -- 可审计：让一行记录脱离代码库也能读对"这题问的是什么"。
  ADD COLUMN question     TEXT        NOT NULL,
  -- 归因：没有这一列，error 题会被当成"零召回不通过"，与"测不了 ≠ 通过"结论偶合。
  -- 用 TEXT 而不是 VARCHAR(64)：这不是分类，是 Python 侧的原文快照（见列注释）。
  -- VARCHAR(64) 超长在 PG 里是**报错拒绝**（22001），不是截断——一条 66 字符的
  -- `RemoteDisconnected: Remote end closed connection without response` 会让整次 run
  -- 在跑到一半时硬中断，而 error 恰恰最容易在网络抖动/服务重启时出现，
  -- 那种失败还会被误读成"评测框架有 bug"，排查方向从第一步就错。
  ADD COLUMN error        TEXT;


-- ---------- 2. answer_full 的完整性：哈希级约束 ----------
-- 用哈希而不是 char_length(answer_full) = answer_chars，理由：
--   char_length 数的是 **code point**，Java String.length() 数的是 **UTF-16 code unit**。
--   补充平面字符（扩展 B 区汉字 U+20000+、emoji）上二者差 1 倍
--   ⇒ 采集侧用 length() 记 answer_chars 时，一条完好的记录会被拒。
--   症状会是"偶发插入失败、只在那几道含生僻字的题上"，而政策文本是 PDF/OCR 抽的，这类字一定出现。
-- 用 sha256(convert_to(...,'UTF8')) 则是字节级对齐，两侧口径唯一。
-- 注：sha256(bytea) 是 PG11+ 的核心函数，PG16 不需要 pgcrypto（已实测可用）。
-- 退化方案只允许 pgcrypto.digest —— **不接受 md5**：md5 只能防意外截断，防不住篡改，
-- 而这张表的结论要在争议时当证据用。
ALTER TABLE eval_case_result
  ADD CONSTRAINT ck_eval_case_answer_full_integrity
  CHECK (answer_full IS NULL OR answer_sha256 IS NULL
         OR encode(sha256(convert_to(answer_full, 'UTF8')), 'hex') = answer_sha256);


-- ---------- 3. error 题必须显式判定 ----------
-- error 非空表示"这题没跑成"。此时 recall_any 必须被显式写成 FALSE（= 计入分母、算不通过），
-- 不允许留 NULL —— 留 NULL 会让它被 *_rate 的分母剔掉，变成"不适用"，
-- 于是"测不了"被读成"通过"。这条口径必须落到 DB，不能只写在 Service 里。
ALTER TABLE eval_case_result
  ADD CONSTRAINT ck_eval_case_error_has_verdict
  CHECK (error IS NULL OR recall_any IS NOT NULL);


-- ---------- 4. eval_run：golden 快照 ----------
-- 只存 golden_sha256 不够：一旦 golden 文件被改，历史 run 就无法重判，
-- 而"重判"正是发布闸与争议复核的入口。95 题约 120KB，成本可忽略。
--
-- 两条铁律（在 Service 层执行，此处只固定数据形状）：
--   (1) 建 run 时必须校验 sha256(规范化后的 golden_snapshot) == golden_sha256，不等就拒绝建单；
--   (2) 判分时必须从本列读 golden，**不得从文件系统读**——否则改一个文件就能让历史结论漂移。
ALTER TABLE eval_run ADD COLUMN golden_snapshot JSONB NOT NULL;

-- 快照的入库形态是 {"sha256":..., "version":..., "path":..., "text": <golden 原文>}。
-- 为什么不是"把 golden 解析成结构化 JSONB 直接存"：JSONB 会规范化（键重排、去空白、数字归一），
-- 规范化之后 sha256 与文件字节不再相等，快照就无法自证"我就是当年那一版"。
-- 而 golden_sha256 的口径不能改：run_eval.py 的 sha256_of(path) 算的是**文件字节**，
-- 改了就跟脚本报告对不上账。所以让快照带上原文，并在这里把不变量钉成约束。
ALTER TABLE eval_run
  ADD CONSTRAINT ck_eval_run_golden_snapshot_integrity
  CHECK (golden_snapshot ? 'text'
         AND encode(sha256(convert_to(golden_snapshot ->> 'text', 'UTF8')), 'hex') = golden_sha256);


-- ---------- 5. 唯一约束的现状说明（本迁移不再新增） ----------
-- 「同一 trial 内同一题只能有一行」已由 V21 的 uk_eval_case 保证：
--   CREATE UNIQUE INDEX uk_eval_case ON eval_case_result (trial_id, case_id);
-- 唯一索引与 UNIQUE 约束在此处的强制力完全等价（错误码同为 23505）。
-- 再 ADD CONSTRAINT ... UNIQUE (trial_id, case_id) 会建出**第二个完全重复的索引**：
-- 只是多一份写放大，不增加任何保证。故此处不重复添加，改由验收用例证明它确实拦得住。


-- ---------- 6. 列注释：把不变量写死在库里 ----------
COMMENT ON COLUMN eval_case_result.answer_full IS $c$
判分的唯一答案输入（全文，不截断）。

完整性由 ck_eval_case_answer_full_integrity 在 DB 层保证：
encode(sha256(convert_to(answer_full,'UTF8')),'hex') 必须等于 answer_sha256，
不等即说明全文未落全（截断/编码问题），插入直接失败，不允许"落了一半也算成功"。

answer_truncated 只描述 answer_preview 的截断，**与判分无关，判分代码不得读取**。
answer_chars 自 V23 起降级为仅供展示，不参与任何约束与判分（见该列注释）。
$c$;

COMMENT ON COLUMN eval_case_result.answer_chars IS $c$
仅供展示，**不参与任何约束、不作为判分输入**（V23 起降级）。

记录口径：answer.codePointCount(0, answer.length())，与 PG 的 length() 同语义。
不拿它做完整性校验的原因：它为 code point 数，而 Java String.length() 为 UTF-16 code unit 数，
补充平面字符（扩展 B 区汉字、emoji）上二者差 1 倍，会把完好记录判成截断。
完整性一律看 answer_sha256（见 ck_eval_case_answer_full_integrity）。
$c$;

COMMENT ON COLUMN eval_case_result.answer_preview IS $c$
仅供展示（页面折叠预览），**判分代码不得读取**：它是截断过的串，
用它判分会把"没答出来"和"答了但被截掉"混成一个结论。
判分只读 answer_full。
$c$;

COMMENT ON COLUMN eval_case_result.question IS $c$
题目原文快照。判据是「脱离代码库也能读对」：只存 case_id 时，
报告里的失败项要对着 golden 文件才能读懂，而 golden 是会被改的；本列把"当时问的是什么"钉在这一行上。
$c$;

COMMENT ON COLUMN eval_case_result.error IS $c$
Python run_eval.py:281 的原文，形状 `{异常类名}: {str(e)}`（如
`TimeoutError: <urlopen error timed out>`、`HTTPError: HTTP Error 502: Bad Gateway`）。

**禁止截断、禁止 trim、禁止大小写归一、禁止改写成枚举**——它是两侧逐题对账的字段，
改一个字对账即挂。

保留原文的理由：timeout / URLError / HTTPError:502 对归因的指向完全不同，
而归类规则本身会演进。归类在 report 侧从前缀派生（^(\w+?)(Error|Exception):），
**不得回写本列**。落了枚举就是把会变的规则冻进历史数据，改一次规则要重刷全表。

它与 recall_any 的组合受 ck_eval_case_error_has_verdict 约束：
error 非空时 recall_any 必须显式写 FALSE。没有这一列时 error 题会被当成"零召回不通过"，
与"测不了 ≠ 通过"的结论偶合，而两者对发布闸的意义完全相反。
$c$;

COMMENT ON COLUMN eval_case_result.sources IS $c$
召回来源快照。**数组顺序即排名：下标 0 = 第 1 位。**

禁止排序、禁止去重、禁止加唯一约束。
同一 chunk 允许出现多次（part 级重复是真实观测，duplicate_rate 依赖它，
去重会把"检索质量退化"这件事擦掉）。

若将来拆表，必须显式保留 rank 列（1-based），不得依赖物理插入顺序。
$c$;

COMMENT ON COLUMN eval_case_result.citations IS $c$
答案中引用的政策/条款快照。与 sources 不同：sources 是"检索召回了什么"，
citations 是"答案引用了什么"。评估 citation_precision 用的是后者，两者不得混用。
$c$;

COMMENT ON COLUMN eval_case_result.gate_reason IS $c$
门禁判定的**原串**（如 shadow:lowScore / reject:coverage=0.31,intent=unmatchable），
不存 pass/shadow/reject 桶。

理由：桶会丢信息——同一个 reject 可能是覆盖率不足、也可能是意图不可匹配，
这两种在不同档位下的分布才是要看的信号；落桶之后只能回头重跑。
$c$;

COMMENT ON COLUMN eval_case_result.attempts IS $c$
重复执行（repeat）的逐次记录。每条里的 status 必须保留三态
success / timeout / error，**不得合并成 error 布尔**。

理由：timeout 是"答案可能对但没等到"，error 是"根本没答案"，
两者对 retrieval 与 LLM 的归因完全不同；合并之后 p95 延迟与失败率会被算成同一个东西。
$c$;

COMMENT ON COLUMN eval_run.golden_snapshot IS $c$
本次 run 使用的 golden 全集快照。

骨架：{"sha256": <文件字节 sha256>, "version": "v3", "path": "/...json", "text": <golden 原文>}。
判分侧读 golden_snapshot->>'text' 再解析；不要读 path 指向的文件——文件会被改。

只存 golden_sha256 不够：一旦 golden 文件被改，历史 run 就无法重判，
而"重判"正是发布闸与争议复核的入口。

为什么要带 text 而不是存结构化 JSONB：JSONB 会规范化，规范化后算不出 golden_sha256
（那是文件字节的哈希，与 run_eval.py 同一口径）。带原文才能让
ck_eval_run_golden_snapshot_integrity 在 DB 层重算比对。

两条铁律：
(1) 建 run 时必须校验 sha256(规范化后的 golden_snapshot) == golden_sha256，不等就拒绝建单；
    本列已用 ck_eval_run_golden_snapshot_integrity 把它变成插入即校验；
(2) 判分时必须从本列读 golden，**不得从文件系统读**——否则改一个文件就能让历史结论漂移。

骨架里的 path 是采集机器的绝对路径，**跨机器无意义**：
`/app/docs/eval/...` 与 `/Users/xxx/...` 可能指向同一份内容，
同一个字符串在不同机器上也可能指向完全不同的内容。
判断"两次 run 是否同一份 golden"的唯一依据是 golden_sha256，
任何人不得用 path 相等做可比性判断——容器重建后路径必变。
（config_hash 同理：它的规范化输入里明确排除 golden path，见 EvalRunService.configHash。）
$c$;

COMMENT ON TABLE eval_case_result IS $c$
一行 = 一个 trial 内的一道题。

**指标列（recall_any / recall_all / top1_hit / zero_sources / polluted / refusal / failure_reason）
是判分结果的缓存，永远不得作为判分输入。**
拿它们回灌判分等于让"上一版判分器的结论"变成"这一版的输入"，
错误会被自我确认，且改判分口径时无法回滚。

判分的输入只有：answer_full + question + sources/citations（快照）+ eval_run.golden_snapshot。
$c$;
