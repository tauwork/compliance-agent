#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
政策合规问答 · 评测跑分器 v3

设计约束（改代码前先读这三条）：
  1. 只测量，不修饰。被测系统返回什么就记什么——重复项只记录、不合并；
     任何"帮系统擦屁股"的归一化都会让分数失去归因能力。
  2. 一个数字一个口径。口径写进报告（payload.definitions），不靠口头说明。
  3. 分层。retrieval 层只读 sources（在调模型之前生成，与模型无关）；
     answer 层读答案文本（仅特定模式适用，不适用时给 null + 原因，不给假数字）。

用法：
    python3 docs/eval/run_eval.py --dry-run                     # 静态校验 + 打印口径，不发请求
    python3 docs/eval/run_eval.py --out docs/eval/run-A.json    # 实跑并落报告（默认 golden-set-v3）
    python3 docs/eval/run_eval.py --split heldout --out ...     # 只跑新增阶段验收题
    python3 docs/eval/run_eval.py --repeat 3 --warmup 3 --out ... # 量化耗时与不稳定性
    python3 docs/eval/run_eval.py --skip-gaps                   # 只跑队A（省调用量）
    python3 docs/eval/run_eval.py --compare a.json b.json       # 对比两份报告，口径不一致则拒比

注意：
  - 脚本自身不调用模型；chat 接口在 deepseek 模式下会由服务端调用，产生用量。
    想要零成本且完全确定的基线，先把服务端切到「未配置/降级」再跑。
  - 只读：不改数据库、不改配置。追问用例用返回的 conversationId 串联。
"""
import argparse
import hashlib
import json
import math
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
from collections import Counter, defaultdict
from pathlib import Path

GOLDEN = Path(__file__).with_name("golden-set-v3.json")
LEGACY_GOLDEN = Path(__file__).with_name("golden-set.json")
REPO = GOLDEN.parents[2]
DEFAULT_BASE = "http://127.0.0.1:8080"

GAP_REASONS = ("no_feature", "needs_fixture")
DIFFICULTIES = ("easy", "medium", "hard")
VARIANTS = ("verbatim", "synonym", "colloquial")
ACTIONS = ("recall", "refuse", "manual")

# 评测写入的会话全部落在该账号名下，避免污染真实用户的聊天历史。
# agent_conversation.user_id 无外键约束（V9__agent_chat.sql），故无需先建用户；
# 若后端实际报约束错误，说明存在隐性约束——此时应由人决定是否建账号，脚本不越权。
EVAL_USER_ID = 9001

CLAUSE_RE = re.compile(r"第[一二三四五六七八九十百零〇\d]+条")
REFUSAL_MARKERS = ("未检索到", "没有检索到", "未找到", "没有相关", "不涉及", "未涉及",
                   "无法确定", "无法回答", "不属于", "请换一个问法", "请咨询")

DEFINITIONS = {
    "_分层": "retrieval 只读 sources（调模型前生成，与模型无关）；answer 读答案文本，仅 deepseek 模式适用（no-hit 视为零依据拒答路径，仍计入 answer 层）。不适用时给 null 和原因，不给假数字",
    "recall_any": "该答的题里，至少命中一个必中组的比例",
    "recall_all": "该答的题里，所有必中组都命中的比例（多意图题的主要压力点）",
    "top1_accuracy": "该答的题里，第一条依据就是合法 golden 依据的比例。降级模式直接念 top1，此值≈体感正确率",
    "zero_source_on_refuse": "该拒的题里 sources 为空的比例。纯检索层事实，不含模型是否肯拒",
    "zero_source_on_recall": "该答的题里 sources 为空的比例。越高说明检索越容易把该答的题判成没依据",
    "sources_returned_avg": "每题平均返回条数，原样统计",
    "sources_distinct_avg": "每题平均去重后条数。与上一项之差 = 重复项吃掉了多少名额",
    "duplicate_rate": "重复项占全部返回项的加权比例，只记录不修正",
    "cross_domain_leaks": "出现禁入政策的题数。只在配了 forbid_policy_contains 的题上统计",
    "forbid_coverage": "配了禁入政策的题数 / 参与统计题数。分母不透明时 leaks 没有意义",
    "forbidden_source_hits": "出现精确禁入条款（policy_contains + clause_no）的题数；只在配了 forbid_sources 的题上统计。一题命中多条也只算 1 题；未配 forbid_sources 时为 null（不是 0）",
    "forbid_source_coverage": "配了精确禁入条款的题数 / 参与统计题数",
    "hit_at_1": "该答的题里，任一必中组落在第 1 位的比例。只看位次，不看组数",
    "hit_at_3": "该答的题里，任一必中组落在前 3 位的比例",
    "hit_at_5": "该答的题里，任一必中组落在前 5 位的比例。当前 maxSources=5，这个值恒等于「有没有召回到」",
    "mrr_at_5": "该答的题里，第一个命中的必中组位次的倒数（第 1 位=1、第 3 位=0.333）的均值；前 5 位都没命中记 0",
    "ndcg_at_5": "该答的题里，按『每个必中组最多算 1 条相关』的二值 nDCG@5：DCG=Σ 1/log2(位次+1)，IDCG 按组数截到 5。注意 49/52 道 dev recall 题只有一个必中组，此时 nDCG@5 与 recall_any 高度同向，不能当成独立证据或额外涨幅来报",
    "_error_口径": "请求失败（error）的题不从任何分母里剔除：recall_any/recall_all/top1_hit/hit_at_k 记 false，mrr/ndcg 记 0，zero_sources 记 false。测不了不等于通过。代价要说清：error 题在 zero_source_on_recall / cross_domain_leaks / forbidden_source_hits 上也表现为『未观测到该缺陷』，这三项会低估。所以报告必须同时看 n_error 与 error_rate——error_rate 高于 5% 时这三个缺陷类指标不构成证据",
    "_null_口径": "null 与 0 是两件事：0 = 测了、没命中；null = 没有题可以测（分母为 0）。所有因分母为 0 而给 null 的指标会集中列在 summary.zero_coverage_metrics 里，不允许被读成 0",
    "split": "dev=历史调参题；heldout=v3 新增阶段验收题。默认全跑，可用 --split 过滤",
    "refusal_accuracy": "该拒的题里，零依据且答案明确说不知道的比例",
    "refuse_no_marker": "该拒的题里，零依据但答案没明说不知道的题数（= 硬编）",
    "over_refusal_rate": "该答的题里，答案明确说不知道的比例。与 refusal_accuracy 互为镜像，防止「见谁都拒」刷分",
    "citation_precision": "答案里引用的「第X条」中，真实出现在 sources 里的比例",
    "field_accuracy": "带 expect_fields 的题里，期望字段值出现在答案中的比例。值为字符串时为字面包含，为列表时为任一命中（表达『两个取值都合法』）",
    "failure_reason": "no_sources=零召回；not_in_top5=有依据但 golden 不在其中；partial_recall=多组只中一部分；top1_wrong=召回了但第一条不对；sources_present=该拒却给了依据；no_refusal_marker=零依据但没明说；not_verified=前置条件未满足，测不了故记不通过；pass=通过；manual=不计分；request_error=请求失败",
    "failure_secondary": "failure_reason 是互斥链、一题只落一个标签，会把『召回到了但第一条不对』压成 partial_recall 里的一个数字。这里补一个可叠加的次要标签，主标签取值集合不变。规则只有一条：主标签为 partial_recall 且 top1_hit 为 false 时附 top1_wrong，其余一律空。它回答的是『已经召回不全的题里，有多少连第一名也错了』。not_in_top5 不挂副标签——它按定义蕴含 top1_hit=false，挂了是结构冗余；『命中在 5 名外』这种位次信息由 hit_at_3/hit_at_5 表达，不另设标签",
    "n_error": "参与统计的题里请求失败（error）的题数",
    "error_rate": "n_error / n_cases。这个数字高于 5% 时，同一份报告里的比率指标都要打折看；超过 20% 基本只能当连通性结论",
    "_未验证": "precondition.satisfied=false 的用例：观测到的输出不能作为该断言的证据，一律记 not_verified（= 不通过），且不从任何分母里剔除。测不了不等于通过，也不等于中性态",
    "client_ms": "从发出 HTTP 请求到收到完整响应的客户端耗时，使用 perf_counter 单调时钟；包含网络与服务端处理，是用户视角的主指标",
    "attempted_latency": "所有尝试（含 error/timeout）的耗时统计；超时请求按实际等待时间计入，避免只统计成功请求造成偏乐观",
    "success_latency": "仅 status=success 的请求耗时统计",
    "server_chat_ms": "服务端 ChatService.chat 返回前的总耗时，不含 HTTP 传输与响应序列化",
    "retrieval_ms": "服务端召回总耗时；其内部 retrieval 字段包含 policy/tokenize/channel/fusion/rerank/gate 分段",
    "latency_percentiles": "p50/p90/p95 使用线性插值；样本很小时只用于定位长尾，不当作稳定容量结论",
}


# ---------------------------------------------------------------- 基础工具

def load_json(path):
    with Path(path).open(encoding="utf-8") as f:
        return json.load(f)


def sha256_of(path):
    h = hashlib.sha256()
    h.update(Path(path).read_bytes())
    return h.hexdigest()[:16]


def git_state():
    try:
        rev = subprocess.run(["git", "-C", str(REPO), "rev-parse", "--short", "HEAD"],
                             capture_output=True, text=True, timeout=5)
        dirty = subprocess.run(["git", "-C", str(REPO), "status", "--porcelain"],
                               capture_output=True, text=True, timeout=5)
        return (rev.stdout.strip() or None), bool(dirty.stdout.strip())
    except Exception:
        return None, None


def post_chat(base, question, conversation_id=None, user_id=1, timeout=60):
    body = {"question": question}
    if conversation_id is not None:
        body["conversationId"] = conversation_id
    req = urllib.request.Request(
        base.rstrip("/") + "/api/agent/chat",
        data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
        headers={
            "Content-Type": "application/json; charset=utf-8",
            "X-User-Id": str(user_id),
            # 只在本评测请求中要求服务端返回分段耗时；普通前端请求不受影响。
            "X-Timing-Debug": "1",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def split_followup(q):
    """'A|B' -> ['A','B']；单轮返回 [q]"""
    return [s.strip() for s in q.split("|") if s.strip()]


def is_refusal(answer, sources):
    """拒答 = 零依据 + 答案明确说不知道。防止模型编造却被判通过。"""
    if sources:
        return False
    a = (answer or "").strip()
    return any(m in a for m in REFUSAL_MARKERS)


def elapsed_ms(start_ns):
    return round((time.perf_counter_ns() - start_ns) / 1_000_000.0, 3)


def percentile(values, p):
    """线性插值百分位；空样本返回 None。"""
    vals = sorted(float(v) for v in values if isinstance(v, (int, float)))
    if not vals:
        return None
    if len(vals) == 1:
        return round(vals[0], 3)
    pos = (len(vals) - 1) * p
    low = int(pos)
    high = min(low + 1, len(vals) - 1)
    frac = pos - low
    return round(vals[low] + (vals[high] - vals[low]) * frac, 3)


def latency_stats(values):
    vals = [float(v) for v in values if isinstance(v, (int, float))]
    if not vals:
        return {"n": 0, "mean": None, "p50": None, "p90": None, "p95": None, "max": None}
    return {
        "n": len(vals),
        "mean": round(sum(vals) / len(vals), 3),
        "p50": percentile(vals, 0.50),
        "p90": percentile(vals, 0.90),
        "p95": percentile(vals, 0.95),
        "max": round(max(vals), 3),
    }


def _error_kind(exc):
    text = str(exc).lower()
    return "timeout" if isinstance(exc, TimeoutError) or "timed out" in text or "timeout" in text else "error"


# ---------------------------------------------------------------- 判定

def source_matches(source, expect):
    return (expect["policy_contains"] in (source.get("policy") or "")
            and source.get("clauseNo") == expect["clause_no"])


def candidates(item):
    """一个必中组的所有可接受项（自身 + alt 替代项）"""
    return [item] + list(item.get("alt") or [])


def group_satisfied(sources, item):
    return any(source_matches(s, c) for s in sources for c in candidates(item))


K_RANK = 5


def _rank_metrics(sources, groups):
    """hit@k / MRR@5 / nDCG@5：只按 golden 必中组算，相关度取二值。

    口径要点（写进 definitions，别只留在这里）：
      - 每个必中组在一条 sources 上最多贡献一次，避免同一组被两条重复源重复计分；
      - nDCG 的 IDCG 按『组数截到 5』，所以多意图题的理想排序是各组各占一位；
      - 49/52 道 dev recall 题只有一个必中组，此时 nDCG@5 与 recall_any 高度同向，
        不是独立证据，不能拿来当"额外涨幅"汇报。
    """
    if not groups:
        return {"hit_at_1": None, "hit_at_3": None, "hit_at_5": None,
                "mrr_at_5": None, "ndcg_at_5": None}
    first_ranks = []
    for g in groups:
        first = None
        for idx, s in enumerate(sources, 1):
            if any(source_matches(s, c) for c in candidates(g)):
                first = idx
                break
        first_ranks.append(first)

    def hit(k):
        return any(r is not None and r <= k for r in first_ranks)

    in_topk = [r for r in first_ranks if r is not None and r <= K_RANK]
    mrr = round(1.0 / min(in_topk), 4) if in_topk else 0.0

    dcg = 0.0
    pending = list(range(len(groups)))
    for idx, s in enumerate(sources[:K_RANK], 1):
        for gi in pending:
            if any(source_matches(s, c) for c in candidates(groups[gi])):
                dcg += 1.0 / math.log2(idx + 1)
                pending.remove(gi)
                break
    idcg = sum(1.0 / math.log2(i + 1) for i in range(1, min(len(groups), K_RANK) + 1))
    return {
        "hit_at_1": hit(1), "hit_at_3": hit(3), "hit_at_5": hit(5),
        "mrr_at_5": mrr,
        "ndcg_at_5": round(dcg / idcg, 4) if idcg else None,
    }


def source_key(source):
    return (source.get("policy") or "", source.get("clauseNo") or "", source.get("content") or "")


def _attempt(base, turns, user_id):
    conv = None
    out = None
    error = None
    turn_results = []
    attempt_started = time.perf_counter_ns()
    for turn in turns:
        turn_started = time.perf_counter_ns()
        try:
            out = post_chat(base, turn, conv, user_id)
            conv = out.get("conversationId", conv)
            timings = out.get("timings") if isinstance(out.get("timings"), dict) else {}
            turn_results.append({
                "question": turn,
                "status": "success",
                "clientMs": elapsed_ms(turn_started),
                "mode": out.get("mode"),
                "retrievalMode": timings.get("retrievalMode"),
                "gateReason": timings.get("gateReason"),
                "serverTimings": timings,
            })
        except (urllib.error.URLError, urllib.error.HTTPError, TimeoutError,
                json.JSONDecodeError, AttributeError) as e:
            error = f"{type(e).__name__}: {e}"
            kind = _error_kind(e)
            turn_results.append({
                "question": turn,
                "status": kind,
                "clientMs": elapsed_ms(turn_started),
                "mode": None,
                "retrievalMode": None,
                "gateReason": None,
                "serverTimings": {},
                "error": error,
            })
            break
    last = turn_results[-1] if turn_results else {}
    timings = last.get("serverTimings") or {}
    return {
        "sources": (out.get("sources") or []) if not error else [],
        "answer": (out.get("answer") or "") if not error else "",
        "mode": last.get("mode"),
        "retrievalMode": last.get("retrievalMode"),
        "gateReason": last.get("gateReason"),
        "timings": timings,
        "clientMs": elapsed_ms(attempt_started),
        "turns": turn_results,
        "error": error,
    }


def eval_case(base, case, user_id, repeat=1):
    """采集 + 判分。发请求只在这里，判分全在 judge_case——两者必须能分开走。"""
    runs = [_attempt(base, split_followup(case["q"]), user_id) for _ in range(max(1, repeat))]
    ok = [r for r in runs if not r["error"]]
    primary = ok[-1] if ok else runs[-1]
    return judge_case(case, primary, runs)


def judge_case(case, primary, runs):
    """纯判分：输入 golden 用例 + 原始观测（不含任何已算好的指标），输出该题的完整记录。

    live 模式与 --from-cases 走的是这同一个函数，这是两份报告能同构的唯一保证。
    本函数不读网络、不读时钟、不写盘。
    """
    ok = [r for r in runs if not r["error"]]
    sources = primary["sources"]
    answer = primary["answer"]
    distinct = {source_key(s) for s in sources}
    top1 = sources[0].get("clauseNo") if sources else None

    rec = {
        "id": case["id"], "cat": case["cat"], "q": case["q"],
        "expect_action": case["expect_action"],
        "difficulty": case.get("difficulty"), "variant": case.get("variant"),
        "clause_key": case.get("clause_key"),
        "tags": case.get("tags") or [],
        "split": case.get("split") or "dev",
        "post_fix": case.get("post_fix", False), "cohort": "B" if case.get("post_fix") else "A",
        "gap_reason": case.get("gap_reason"),
        "forbid_configured": bool(case.get("forbid_policy_contains")),
        "forbid_sources_configured": bool(case.get("forbid_sources")),
        "error": primary["error"], "mode": primary["mode"],
        "sources": sources,
        "sources_returned": len(sources),
        "sources_distinct": len(distinct),
        "duplicate_count": len(sources) - len(distinct),
        "top1": top1,
        "zero_sources": not sources,
        "answer": answer,
        "timings": primary.get("timings") or {},
        "retrievalMode": primary.get("retrievalMode"),
        "gateReason": primary.get("gateReason"),
        "clientMs": primary.get("clientMs"),
        "attempts": [
            {
                "run": run_no + 1,
                "turn": turn_no + 1,
                **turn,
            }
            for run_no, run in enumerate(runs)
            for turn_no, turn in enumerate(run.get("turns") or [])
        ],
        "verified": True, "unverified_reason": None, "observed_failure_reason": None,
        "refused": None, "recall_any": None, "recall_all": None, "top1_hit": None,
        "hit_at_1": None, "hit_at_3": None, "hit_at_5": None,
        "mrr_at_5": None, "ndcg_at_5": None,
        "missing_groups": [], "polluted": [], "forbidden_hits": [],
        "failure_reason": None, "failure_secondary": [],
        "citations": [], "invalid_citations": [], "field_hits": {},
    }

    if primary["error"]:
        rec["failure_reason"] = "request_error"
        # 测不了不等于通过：请求失败的题留在分母里，且所有"通过即得分"的字段显式记 False。
        # zero_sources 也记 False——error 题实测 sources 确实为空，但那是没测到，不是"零召回"。
        for k in ("refused", "recall_any", "recall_all", "top1_hit",
                  "hit_at_1", "hit_at_3", "hit_at_5", "zero_sources"):
            rec[k] = False
        for k in ("mrr_at_5", "ndcg_at_5"):
            rec[k] = 0.0
    elif case["expect_action"] == "manual":
        rec["failure_reason"] = "manual"
    else:
        # 所有题都判一次"答案是否明确拒答"，供 over_refusal_rate 使用
        rec["refused"] = is_refusal(answer, sources)

    if rec["failure_reason"]:
        pass
    elif case["expect_action"] == "refuse":
        if sources:
            rec["failure_reason"] = "sources_present"
        elif not rec["refused"]:
            rec["failure_reason"] = "no_refusal_marker"
        else:
            rec["failure_reason"] = "pass"
    else:  # recall
        groups = case.get("expect_sources") or []
        hits = [group_satisfied(sources, g) for g in groups]
        rec["missing_groups"] = [i for i, h in enumerate(hits) if not h]
        rec["recall_all"] = all(hits) if hits else None
        rec["recall_any"] = any(hits) if hits else None
        rec["top1_hit"] = bool(sources and groups and any(
            source_matches(sources[0], c) for g in groups for c in candidates(g)))
        rec.update(_rank_metrics(sources, groups))
        if not sources:
            rec["failure_reason"] = "no_sources"
        elif not rec["recall_any"]:
            rec["failure_reason"] = "not_in_top5"
        elif not rec["recall_all"]:
            rec["failure_reason"] = "partial_recall"
        elif not rec["top1_hit"]:
            rec["failure_reason"] = "top1_wrong"
        else:
            rec["failure_reason"] = "pass"

    # 前置条件未满足 → 观测到的输出不能作为该断言的证据（§未验证即不通过）
    # 不排除出分母、不洗白成 pass、不另设"blocked"这种中性态：测不了就是没通过。
    pre = case.get("precondition") or {}
    if pre and pre.get("satisfied") is not True:
        rec["verified"] = False
        rec["unverified_reason"] = pre.get("desc") or "前置条件未满足"
        rec["observed_failure_reason"] = rec["failure_reason"]  # 降级下的观测值，仅供排查
        rec["failure_reason"] = "not_verified"
        for k in ("recall_any", "recall_all", "top1_hit", "refused", "zero_sources",
                  "hit_at_1", "hit_at_3", "hit_at_5"):
            rec[k] = False
        for k in ("mrr_at_5", "ndcg_at_5"):
            rec[k] = 0.0

    # 跨域泄漏对所有题都算：只在 recall 分支算会让 14 道 refuse 题完全不可见——
    # refuse 题恰恰最可能召回别域政策，那是"该拒却给了别域依据"，比 recall 题泄漏更严重。
    rec["polluted"] = [s.get("policy", "")[:30] for s in sources
                       if any(p in (s.get("policy") or "")
                              for p in case.get("forbid_policy_contains") or [])]

    # 主标签是互斥链，一次只能落一个。这里补一个可叠加的次要标签，主标签取值集合不变。
    # 只挂 partial_recall：not_in_top5 按定义就是 recall_any=False，必然蕴含 top1_hit=False，
    # 给它挂 top1_wrong 是结构冗余、零信息量，只会把 failure_secondary_top 灌水。
    # 也不引入 hit_beyond_5 之类的新标签——hit_at_3/hit_at_5 已经表达了"命中在 5 名外"。
    if rec["failure_reason"] == "partial_recall" and rec["top1_hit"] is False:
        rec["failure_secondary"] = ["top1_wrong"]
    # recall_all 为真但 top1_hit 为假时，互斥链已把主标签落成 top1_wrong，无需再叠。

    forbids = []
    for item in case.get("forbid_sources") or []:
        forbids.extend(candidates(item))
    if forbids:
        rec["forbidden_hits"] = [
            f"{s.get('policy') or ''}·{s.get('clauseNo') or ''}"
            for s in sources
            if any(source_matches(s, item) for item in forbids)
        ]

    # 引用检查：答案里出现的条号必须真实存在于 sources（只对答案层有意义）
    cited = CLAUSE_RE.findall(answer or "")
    present = {s.get("clauseNo") for s in sources}
    rec["citations"] = cited
    rec["invalid_citations"] = [c for c in cited if c not in present]

    fields = case.get("expect_fields") or {}
    if fields:
        # 值可为字符串（字面包含）或列表（任一命中）。列表用于表达"两个部门都合法"，
        # 避免把 "A或B" 写成一个字符串导致判定永远为 false（假红）。
        rec["field_hits"] = {k: (any(x in (answer or "") for x in (v if isinstance(v, list) else [v])))
                             for k, v in fields.items()}

    rec["repeat"] = {
        "runs": len(runs), "errors": len(runs) - len(ok),
        "top1_values": sorted({(r["sources"][0].get("clauseNo") if r["sources"] else None)
                               for r in ok}, key=lambda x: str(x)),
        "top1_stable": (len({(r["sources"][0].get("clauseNo") if r["sources"] else None)
                             for r in ok}) <= 1) if ok else None,
        "client_ms_values": [r.get("clientMs") for r in runs],
        "client_ms": latency_stats([r.get("clientMs") for r in runs]),
    }
    return rec


# ---------------------------------------------------------------- 聚合

def _rate(rows, key):
    """分母只计『该字段有值』的行：None 表示这题不适用该口径（如 refuse 题没有 recall_any），
    把它算进分母会让不适用题伪装成不通过。分母为 0 时返回 None（不是 0）。"""
    vals = [bool(r.get(key)) for r in rows if r.get(key) is not None]
    return round(sum(vals) / len(vals), 3) if vals else None


def _mean(rows, key):
    """连续值（mrr / ndcg）的均值口径，同样只对『有值』的行取平均。"""
    vals = [r.get(key) for r in rows if isinstance(r.get(key), (int, float))]
    return round(sum(vals) / len(vals), 4) if vals else None


def _scored(records):
    """只排除 manual（人工确认 golden 的题）。

    error 不排除：剔除失败请求会让"超时越多、分数越好看"，直接违背"测不了≠通过"。
    error 题的判定字段在 eval_case 里已经显式写成 False/0，故它们以"不通过"进入分母。
    """
    return [r for r in records if r["expect_action"] != "manual"]


def retrieval_metrics(records):
    rows = _scored(records)
    rec_rows = [r for r in rows if r["expect_action"] == "recall"]
    ref_rows = [r for r in rows if r["expect_action"] == "refuse"]
    forbid_rows = [r for r in rows if r["forbid_configured"]]
    forbid_source_rows = [r for r in rows if r["forbid_sources_configured"]]

    returned = sum(r["sources_returned"] for r in rows)
    distinct = sum(r["sources_distinct"] for r in rows)
    n_error = sum(1 for r in rows if r["error"])
    return {
        "n_cases": len(rows),
        "n_recall": len(rec_rows),
        "n_refuse": len(ref_rows),
        "n_error": n_error,
        "error_rate": round(n_error / len(rows), 3) if rows else None,
        "recall_any": _rate(rec_rows, "recall_any"),
        "recall_all": _rate(rec_rows, "recall_all"),
        "top1_accuracy": _rate(rec_rows, "top1_hit"),
        "zero_source_on_refuse": _rate(ref_rows, "zero_sources"),
        "zero_source_on_recall": _rate(rec_rows, "zero_sources"),
        "hit_at_1": _rate(rec_rows, "hit_at_1"),
        "hit_at_3": _rate(rec_rows, "hit_at_3"),
        "hit_at_5": _rate(rec_rows, "hit_at_5"),
        "mrr_at_5": _mean(rec_rows, "mrr_at_5"),
        "ndcg_at_5": _mean(rec_rows, "ndcg_at_5"),
        "sources_returned_avg": round(returned / len(rows), 2) if rows else None,
        "sources_distinct_avg": round(distinct / len(rows), 2) if rows else None,
        "duplicate_rate": round((returned - distinct) / returned, 3) if returned else None,
        # 两项禁止统计都是"只在配了的题上算"。一题都没配时给 null 而不是 0：
        # 0 会被读成"零泄漏/零命中"，实际是"没测"。
        "cross_domain_leaks": (sum(1 for r in forbid_rows if r["polluted"])
                               if forbid_rows else None),
        "forbid_coverage": f"{len(forbid_rows)}/{len(rows)}",
        "forbidden_source_hits": (sum(1 for r in forbid_source_rows if r["forbidden_hits"])
                                  if forbid_source_rows else None),
        "forbid_source_coverage": f"{len(forbid_source_rows)}/{len(rows)}",
    }


def _gate_bucket(reason):
    if not reason:
        return "none"
    if reason.startswith("reject:"):
        return "reject"
    if reason.startswith("shadow:"):
        return "shadow"
    if reason == "off":
        return "off"
    if reason in ("no-library", "empty-question", "no-policy", "no-candidate", "no-row"):
        return "no-gate"
    return "pass"


def _attempt_rows(records):
    rows = []
    for rec in records:
        for a in rec.get("attempts") or []:
            item = dict(a)
            item["case_id"] = rec.get("id")
            item["cat"] = rec.get("cat")
            item["cohort"] = rec.get("cohort")
            rows.append(item)
    return rows


def _latency_group(rows):
    success = [r for r in rows if r.get("status") == "success"]
    return {
        "n_attempts": len(rows),
        "n_success": len(success),
        "n_timeout": sum(1 for r in rows if r.get("status") == "timeout"),
        "n_error": sum(1 for r in rows if r.get("status") == "error"),
        "client_attempted": latency_stats([r.get("clientMs") for r in rows]),
        "client_success": latency_stats([r.get("clientMs") for r in success]),
        "server_chat_success": latency_stats([
            (r.get("serverTimings") or {}).get("chatTotalMs") for r in success
        ]),
        "retrieval_success": latency_stats([
            ((r.get("serverTimings") or {}).get("retrieval") or {}).get("totalMs")
            for r in success
        ]),
    }


def latency_metrics(records):
    rows = _attempt_rows(records)
    if not rows:
        return {"n_attempts": 0}

    def by(key_fn):
        buckets = defaultdict(list)
        for row in rows:
            buckets[str(key_fn(row))].append(row)
        return {k: _latency_group(v) for k, v in sorted(buckets.items())}

    out = _latency_group(rows)
    out.update({
        "by_mode": by(lambda r: r.get("mode") or "unknown"),
        "by_gate": by(lambda r: _gate_bucket(r.get("gateReason"))),
        "by_rerank": by(lambda r: "rerank" if "rerank" in (r.get("retrievalMode") or "") else "no-rerank"),
        "by_category": by(lambda r: r.get("cat") or "unknown"),
        "by_turn": by(lambda r: r.get("turn") or 0),
    })
    return out


def answer_metrics(records, mode):
    rows = _scored(records)
    rec_rows = [r for r in rows if r["expect_action"] == "recall"]
    ref_rows = [r for r in rows if r["expect_action"] == "refuse"]
    field_rows = [r for r in rows if r["field_hits"]]

    empty = {k: None for k in ("refusal_accuracy", "refuse_no_marker", "over_refusal_rate",
                               "citation_precision", "cases_with_invalid_citation",
                               "field_accuracy", "n_field_cases")}
    observed = {r.get("mode") for r in rows if r.get("mode")}
    # no-hit 是「检索层零依据」的合法路径，不是答案层不适用：
    # 它没有调 LLM，但拒答/零依据这些事实仍可判定。只有出现 demo-fallback 等
    # 非 LLM 模式时，答案层指标才不适用。
    if not observed or not observed.issubset({"deepseek", "no-hit"}):
        seen = "/".join(sorted(observed)) or str(mode)
        return dict(empty, applicable=False,
                    reason=f"当前观测模式为 {seen}：答案由条款原文拼接或未调用 LLM，拒答/引用/字段类指标不反映真实问答能力")
    if not rows:
        return dict(empty, applicable=False, reason="无有效记录")

    total_cited = sum(len(r["citations"]) for r in rows)
    valid_cited = sum(len(r["citations"]) - len(r["invalid_citations"]) for r in rows)
    field_total = sum(len(r["field_hits"]) for r in field_rows)
    field_hit = sum(sum(1 for v in r["field_hits"].values() if v) for r in field_rows)
    return {
        "applicable": True,
        "reason": None,
        "refusal_accuracy": _rate(ref_rows, "refused"),
        "refuse_no_marker": sum(1 for r in ref_rows if r["zero_sources"] and not r["refused"]),
        "over_refusal_rate": _rate(rec_rows, "refused"),
        "citation_precision": round(valid_cited / total_cited, 3) if total_cited else None,
        "cases_with_invalid_citation": sum(1 for r in rows if r["invalid_citations"]),
        "field_accuracy": round(field_hit / field_total, 3) if field_total else None,
        "n_field_cases": len(field_rows),
    }


def _group(rows, key):
    out = {}
    buckets = defaultdict(list)
    for r in rows:
        if r.get(key):
            buckets[r[key]].append(r)
    for k, bucket in sorted(buckets.items()):
        rec_rows = [r for r in bucket if r["expect_action"] == "recall"]
        forbid_bucket = [r for r in bucket if r["forbid_configured"]]
        out[k] = {
            "n": len(bucket),
            "recall_any": _rate(rec_rows, "recall_any"),
            "recall_all": _rate(rec_rows, "recall_all"),
            "top1_accuracy": _rate(rec_rows, "top1_hit"),
            "leaks": (sum(1 for r in forbid_bucket if r["polluted"])
                      if forbid_bucket else None),
        }
    return out


def _group_tags(rows):
    buckets = defaultdict(list)
    for r in rows:
        for tag in r.get("tags") or []:
            buckets[tag].append(r)
    out = {}
    for k, bucket in sorted(buckets.items()):
        rec_rows = [r for r in bucket if r["expect_action"] == "recall"]
        forbid_bucket = [r for r in bucket if r["forbid_configured"]]
        forbid_src_bucket = [r for r in bucket if r["forbid_sources_configured"]]
        out[k] = {
            "n": len(bucket),
            "recall_any": _rate(rec_rows, "recall_any"),
            "recall_all": _rate(rec_rows, "recall_all"),
            "top1_accuracy": _rate(rec_rows, "top1_hit"),
            "leaks": (sum(1 for r in forbid_bucket if r["polluted"])
                      if forbid_bucket else None),
            "forbidden_source_hits": (sum(1 for r in forbid_src_bucket if r["forbidden_hits"])
                                      if forbid_src_bucket else None),
        }
    return out


def _verified_split(rows):
    """把未验证的用例单独点名，但不从任何分母里拿掉。"""
    rows = _scored(rows)
    un = [r for r in rows if r.get("verified") is False]
    return {
        "n_verified": len(rows) - len(un),
        "n_unverified": len(un),
        "unverified_ids": [r["id"] for r in un],
    }


def aggregate(records, mode):
    """不设顶层混合总分：A / B / all 三块并列，避免被误读为总分。"""
    a = [r for r in records if r["cohort"] == "A"]
    b = [r for r in records if r["cohort"] == "B"]
    rows = _scored(records)
    return {
        "headline_cohort": "A",
        "A": dict(retrieval_metrics(a), answer=answer_metrics(a, mode),
                  latency=latency_metrics(a), **_verified_split(a)),
        "B": dict(retrieval_metrics(b), answer=answer_metrics(b, mode),
                  latency=latency_metrics(b), **_verified_split(b),
                  gap_reasons=dict(Counter(r.get("gap_reason") or "unknown" for r in b))),
        "all": dict(retrieval_metrics(records), answer=answer_metrics(records, mode),
                    latency=latency_metrics(records), **_verified_split(records)),
        "by_category": _group(rows, "cat"),
        "by_variant": _group(rows, "variant"),
        "by_difficulty": _group(rows, "difficulty"),
        "by_split": _group(rows, "split"),
        "by_tag": _group_tags(rows),
        "by_clause": _group([r for r in rows if r["cat"] == "matrix"], "clause_key"),
        "failure_reasons": dict(Counter(r["failure_reason"] for r in records)),
        # 主标签互斥链落一个，次要标签可叠加；这里只报 top5，避免长尾淹没主因。
        "failure_secondary_top": dict(Counter(
            s for r in records for s in (r.get("failure_secondary") or [])
        ).most_common(5)),
    }


_COVERAGE_NONE_KEYS = (
    "recall_any", "recall_all", "top1_accuracy", "zero_source_on_refuse",
    "zero_source_on_recall", "hit_at_1", "hit_at_3", "hit_at_5", "mrr_at_5", "ndcg_at_5",
    "sources_returned_avg", "sources_distinct_avg", "duplicate_rate",
    "cross_domain_leaks", "forbidden_source_hits", "error_rate",
)


def zero_coverage_metrics(block):
    """把"分母为 0 所以给 null"和"覆盖率 0/N"的指标集中点名。

    null 与 0 必须能区分：0 = 测了没命中；null = 没有题可以测。
    不点名的 null 在报表里会被读成 0（"零泄漏"），那是最危险的一种假绿。
    """
    out = [k for k in _COVERAGE_NONE_KEYS if block.get(k) is None]
    for k in ("forbid_coverage", "forbid_source_coverage"):
        v = block.get(k)
        if isinstance(v, str):
            num, _, den = v.partition("/")
            if den in ("", "0") or num == "0":
                out.append(f"{k}={v}")
    ans = block.get("answer") or {}
    if ans.get("applicable"):
        for k in ("refusal_accuracy", "over_refusal_rate", "citation_precision",
                  "field_accuracy", "refuse_no_marker"):
            if ans.get(k) is None:
                out.append(f"answer.{k}")
    return out


# ---------------------------------------------------------------- 校验

def validate_cases(data):
    errors = []
    if not isinstance(data, dict) or "cases" not in data:
        return ["golden-set 缺少 cases 字段"]
    cats = set(data.get("categories", {}))
    seen = set()
    required = {"id", "cat", "q", "expect_action", "expect_sources", "difficulty"}
    for i, c in enumerate(data["cases"]):
        tag = c.get("id", f"#{i}")
        for k in sorted(required - c.keys()):
            errors.append(f"{tag}: 缺字段 {k}")
        if c.get("id") in seen:
            errors.append(f"{tag}: id 重复")
        seen.add(c.get("id"))
        if cats and c.get("cat") not in cats:
            errors.append(f"{tag}: 未知分类 {c.get('cat')}")
        if c.get("expect_action") not in ACTIONS:
            errors.append(f"{tag}: 非法 expect_action {c.get('expect_action')}")
        if c.get("difficulty") and c["difficulty"] not in DIFFICULTIES:
            errors.append(f"{tag}: 非法 difficulty {c['difficulty']}")
        if c.get("cat") == "matrix":
            if c.get("variant") not in VARIANTS:
                errors.append(f"{tag}: matrix 类必须带合法 variant")
            if not c.get("clause_key"):
                errors.append(f"{tag}: matrix 类必须带 clause_key")
        elif c.get("variant"):
            errors.append(f"{tag}: 非 matrix 类不该带 variant")
        if c.get("expect_action") == "recall" and not c.get("expect_sources"):
            errors.append(f"{tag}: recall 类但 expect_sources 为空")
        for j, e in enumerate(c.get("expect_sources") or []):
            if not e.get("policy_contains") or not e.get("clause_no"):
                errors.append(f"{tag}: expect_sources[{j}] 缺 policy_contains/clause_no")
            for k, a in enumerate(e.get("alt") or []):
                if not a.get("policy_contains") or not a.get("clause_no"):
                    errors.append(f"{tag}: expect_sources[{j}].alt[{k}] 缺字段")
        for j, e in enumerate(c.get("forbid_sources") or []):
            if not isinstance(e, dict):
                errors.append(f"{tag}: forbid_sources[{j}] 必须是对象")
                continue
            if not e.get("policy_contains") or not e.get("clause_no"):
                errors.append(f"{tag}: forbid_sources[{j}] 缺 policy_contains/clause_no")
            for k, a in enumerate(e.get("alt") or []):
                if not a.get("policy_contains") or not a.get("clause_no"):
                    errors.append(f"{tag}: forbid_sources[{j}].alt[{k}] 缺字段")
        if not isinstance(c.get("tags", []), list):
            errors.append(f"{tag}: tags 必须是字符串数组")
        if c.get("split") is not None and c.get("split") not in ("dev", "heldout"):
            errors.append(f"{tag}: split 只能是 dev/heldout")
        if c.get("post_fix"):
            if c.get("gap_reason") not in GAP_REASONS:
                errors.append(f"{tag}: post_fix 但 gap_reason 缺失或非法，可选 {'/'.join(GAP_REASONS)}")
        elif c.get("gap_reason"):
            errors.append(f"{tag}: 非 post_fix 却带 gap_reason，二者应二选一")
        pre = c.get("precondition")
        if pre is not None:
            if not isinstance(pre, dict):
                errors.append(f"{tag}: precondition 必须写成对象（含 desc / satisfied / fixture），"
                              f"字符串无法被判定，等于把假绿留给读者")
            else:
                if not isinstance(pre.get("satisfied"), bool):
                    errors.append(f"{tag}: precondition.satisfied 必须是 true/false")
                if not pre.get("desc"):
                    errors.append(f"{tag}: precondition.desc 为空")
                fx = pre.get("fixture")
                if fx and not (GOLDEN.parent.parent.parent / fx).exists():
                    errors.append(f"{tag}: precondition.fixture 指向的文件不存在：{fx}")
        # 评测集里不允许出现任何造数/改数指令（含已废弃的 fixture 字段）
        for forbidden in ("fixture", "setup_sql", "teardown_sql", "seed_sql", "update_sql"):
            if c.get(forbidden):
                errors.append(f"{tag}: 不允许出现 {forbidden} 字段——评测只读，"
                              f"造数只能靠注入依赖或一次性隔离库，不得写在用例里")
            if isinstance(pre, dict) and pre.get(forbidden):
                errors.append(f"{tag}: precondition.{forbidden} 违反只读原则，请删除")
        if c.get("gap_reason") == "needs_fixture" and not isinstance(pre, dict):
            errors.append(f"{tag}: gap_reason=needs_fixture 必须给结构化 precondition，"
                          f"否则无法判定它到底测没测")
    return errors


# ---------------------------------------------------------------- 对比

def compare(path_a, path_b):
    a, b = load_json(path_a), load_json(path_b)
    pa, pb = a.get("provenance", {}), b.get("provenance", {})
    blockers = []
    if pa.get("mode") != pb.get("mode"):
        blockers.append(f"模式不同：{pa.get('mode')} vs {pb.get('mode')}")
    if pa.get("golden_sha256") != pb.get("golden_sha256"):
        blockers.append(f"评测集不同：{pa.get('golden_sha256')} vs {pb.get('golden_sha256')}")
    if pa.get("cases_run") != pb.get("cases_run"):
        blockers.append(f"实跑题数不同：{pa.get('cases_run')} vs {pb.get('cases_run')}")
    if pa.get("repeat") != pb.get("repeat"):
        blockers.append(f"重复次数不同：{pa.get('repeat')} vs {pb.get('repeat')}")
    if pa.get("split_filter") != pb.get("split_filter"):
        blockers.append(f"split 过滤不同：{pa.get('split_filter')} vs {pb.get('split_filter')}")
    ua, ub = pa.get("unverified_ids") or [], pb.get("unverified_ids") or []
    if ua != ub:
        blockers.append(f"未验证用例集不同：{ua} vs {ub}（前后测的不是同一批题）")
    if blockers:
        print("拒绝对比（口径不一致，比出来的差异无法归因）：")
        for x in blockers:
            print("  -", x)
        return 2

    print(f"对比 {path_a}  →  {path_b}")
    print(f"模式 {pa.get('mode')} ｜ 评测集 {pa.get('golden_sha256')} ｜ 题数 {pa.get('cases_run')}")
    # 回放报告与实跑报告可以比（数字本来就该相等），但读报告的人不该以为
    # 两边都是重测出来的耗时——耗时字段在回放模式里是原样搬过来的记录值。
    replay_side = [p for p in (pa, pb) if p.get("source") == "from-cases"]
    if replay_side:
        print("注：其中一份来自回放判分（source=from-cases），耗时字段原样来自记录，非本次重测。")
    print(f"\n{'指标':<26}{'A':>10}{'B':>10}{'变化':>10}")
    sa, sb = a["summary"]["A"], b["summary"]["A"]
    for k in ("recall_any", "recall_all", "top1_accuracy", "hit_at_1", "hit_at_3", "hit_at_5",
              "mrr_at_5", "ndcg_at_5", "zero_source_on_recall",
              "duplicate_rate", "cross_domain_leaks"):
        va, vb = sa.get(k), sb.get(k)
        delta = round(vb - va, 3) if isinstance(va, (int, float)) and isinstance(vb, (int, float)) else None
        print(f"{k:<26}{str(va):>10}{str(vb):>10}{str(delta):>10}")

    # 耗时只在两份报告都带 timings 时显示；否则不制造 0 值假象。
    la = sa.get("latency") or {}
    lb = sb.get("latency") or {}
    ca = (la.get("client_success") or {}).get("p50")
    cb = (lb.get("client_success") or {}).get("p50")
    if ca is not None and cb is not None:
        print()
        print(f"{'client_p50_ms':<26}{str(ca):>10}{str(cb):>10}{str(round(cb - ca, 3)):>10}")
        for key, label in (("p90", "client_p90_ms"), ("p95", "client_p95_ms")):
            va = (la.get("client_success") or {}).get(key)
            vb = (lb.get("client_success") or {}).get(key)
            delta = round(vb - va, 3) if isinstance(va, (int, float)) and isinstance(vb, (int, float)) else None
            print(f"{label:<26}{str(va):>10}{str(vb):>10}{str(delta):>10}")
        ra = (la.get("retrieval_success") or {}).get("p95")
        rb = (lb.get("retrieval_success") or {}).get("p95")
        if ra is not None and rb is not None:
            print(f"{'retrieval_p95_ms':<26}{str(ra):>10}{str(rb):>10}{str(round(rb - ra, 3)):>10}")
    if sa.get("answer", {}).get("applicable") and sb.get("answer", {}).get("applicable"):
        print()
        for k in ("refusal_accuracy", "over_refusal_rate", "citation_precision", "field_accuracy"):
            va, vb = sa["answer"].get(k), sb["answer"].get(k)
            delta = round(vb - va, 3) if isinstance(va, (int, float)) and isinstance(vb, (int, float)) else None
            print(f"{k:<26}{str(va):>10}{str(vb):>10}{str(delta):>10}")
    return 0


# ---------------------------------------------------------------- 报告装配 / 只判分回放

def finalize_summary(records):
    """summary 的唯一装配点。live 与 --from-cases 共用，避免两套口径慢慢漂开。"""
    modes = sorted({r["mode"] for r in records if r.get("mode")})
    mode = modes[0] if len(modes) == 1 else ("mixed" if modes else None)
    summary = aggregate(records, mode)
    # 分母为 0 的指标集中点名（null ≠ 0）。顶层给 all 口径，A/B 各自也留一份。
    summary["A"]["zero_coverage_metrics"] = zero_coverage_metrics(summary["A"])
    summary["B"]["zero_coverage_metrics"] = zero_coverage_metrics(summary["B"])
    summary["all"]["zero_coverage_metrics"] = zero_coverage_metrics(summary["all"])
    summary["zero_coverage_metrics"] = summary["all"]["zero_coverage_metrics"]
    return summary, modes, mode


def answer_detail(records):
    """答案层明细行的唯一装配点（报告 payload 与终端打印共用同一份数据）。"""
    mode_dist = dict(Counter((r.get("mode") or "unknown") for r in records))
    llm_used = any(m == "deepseek" for m in mode_dist)
    rows = [{
        "id": r["id"],
        "q": r["q"],
        "cat": r.get("cat"),
        "split": r.get("split"),
        "mode": r.get("mode"),
        "answer_chars": len(r.get("answer") or ""),
        "answer_preview": (r.get("answer") or "")[:300],
        "sources_count": r["sources_returned"],
        "expect_fields_hit": r.get("field_hits") or {},
        "invalid_citations": r.get("invalid_citations") or [],
        "error": r.get("error"),
    } for r in records]
    return mode_dist, llm_used, rows


def build_payload(records, summary, modes, mode, answer_block, provenance):
    """报告外层结构的唯一装配点。

    live 与 --from-cases 都从这里出 payload，所以两份报告天然同构——
    这是"只判分模式"能被 --compare 接受、并可与历史基线逐字段对照的前提。
    """
    mode_dist, llm_used, answer_rows = answer_block
    return {
        "provenance": provenance,
        "definitions": DEFINITIONS,
        "answer_mode_distribution": mode_dist,
        "answers": {
            "llm_used": llm_used,
            "mode_distribution": mode_dist,
            "note": ("llm_used=false：本次未调用 LLM，answer_chars / expect_fields_hit 只反映"
                     "条款原文拼接结果，不反映生成能力，不得作为答案层结论")
                    if not llm_used else "llm_used=true：answer 由 deepseek 生成",
            "questions": answer_rows,
        },
        "summary": summary,
        "records": records,
    }


def _norm_attempt(a, where):
    """把一条原始观测规整成 _attempt() 的输出形状。

    error 题必须与 live 一致地清空 sources/answer：_attempt 的 error 分支就是这么做的
    （L297-298）。否则回放时 error 题会带着"半截响应"进判分，
    zero_sources / polluted / forbidden_hits 会被这些残值污染。
    """
    if not isinstance(a, dict):
        raise ValueError(f"{where}: 观测必须是对象")
    err = a.get("error")
    return {
        "sources": [] if err else (a.get("sources") or []),
        "answer": "" if err else (a.get("answer") or ""),
        "mode": a.get("mode"),
        "retrievalMode": a.get("retrievalMode"),
        "gateReason": a.get("gateReason"),
        "timings": a.get("timings") if isinstance(a.get("timings"), dict) else {},
        "clientMs": a.get("clientMs"),
        "turns": a.get("turns") if isinstance(a.get("turns"), list) else [],
        "error": err,
    }


def run_from_cases(args):
    """只判分不发请求。

    入参：一份 case 记录数组，每条 = 一道题在一轮里的原始观测（不给任何已算好的指标）。
    行为：配上 golden 的期望值，走 judge_case（与 live 同一个函数），输出同构报告。
    """
    golden_path = Path(args.golden)
    data = load_json(golden_path)
    errs = validate_cases(data)
    if errs:
        print(f"golden 静态校验失败（{len(errs)} 处）：")
        for e in errs:
            print("  -", e)
        return 1
    by_id = {c["id"]: c for c in data["cases"]}

    recs_path = Path(args.from_cases)
    raw = load_json(recs_path)
    items = raw.get("cases") if isinstance(raw, dict) else raw
    if not isinstance(items, list):
        print('case 记录必须是数组，或形如 {"cases": [...]} 的对象')
        return 1

    pending, problems = [], []
    # 重复 id 先查：重复会让 n_cases 变大，而其它比率仍然"看起来正常"，
    # 不盯着分母根本发现不了。case 记录来自 DB，本应 (trial_id, case_id) 唯一。
    id_counts = Counter(item.get("id") for item in items if isinstance(item, dict))
    dups = sorted(cid for cid, n in id_counts.items() if n > 1)
    if dups:
        print("case 记录存在重复 id（(trial_id, case_id) 本应唯一，重复说明导出有 bug）：")
        for cid in dups:                       # 全部列出，不只报第一个
            print(f"  - {cid}：出现 {id_counts[cid]} 次")
        return 1

    for n, item in enumerate(items, 1):
        if not isinstance(item, dict):
            problems.append(f"#{n}: 必须是对象")
            continue
        cid = item.get("id")
        case = by_id.get(cid)
        if case is None:
            problems.append(f"#{n} id={cid}: golden 里没有这道题"
                            f"（判分需要 golden 的 expect_action/expect_sources，不能凭空判）")
            continue
        runs_raw = item.get("runs")
        if runs_raw is None:
            runs_raw = [item]      # 单轮简写：整条记录本身就是一次观测
        if not isinstance(runs_raw, list) or not runs_raw:
            problems.append(f"#{n} id={cid}: runs 必须是非空数组")
            continue
        try:
            runs = [_norm_attempt(r, f"#{n} id={cid} run[{i}]") for i, r in enumerate(runs_raw)]
        except ValueError as e:
            problems.append(str(e))
            continue
        pending.append((case, runs))

    # 不静默跳过：漏一条 case 就是漏一题分数，而报告里看不出来。
    if problems:
        print(f"case 记录校验失败（{len(problems)} 处）：")
        for p in problems:
            print("  -", p)
        return 1

    if args.dry_run:
        print(f"case 记录 {len(pending)} 条，golden {len(data['cases'])} 条，全部对得上。")
        print("dry-run：未判分、未落盘。")
        return 0

    records = []
    for case, runs in pending:
        ok = [r for r in runs if not r["error"]]
        primary = ok[-1] if ok else runs[-1]
        records.append(judge_case(case, primary, runs))

    if args.skip_gaps:
        records = [r for r in records if r["cohort"] != "B"]
    if args.split:
        records = [r for r in records if r["split"] == args.split]

    summary, modes, mode = finalize_summary(records)
    commit, dirty = git_state()
    now = time.strftime("%Y-%m-%d %H:%M:%S")
    provenance = {
        "source": "from-cases",
        "mode": mode, "modes_seen": modes,
        "mode_source": "从 case 记录的 mode 字段观测，非请求参数；本次未发任何请求",
        "base_url": None,
        "cases_file": str(recs_path),
        "cases_sha256": sha256_of(recs_path),
        "golden_version": data["meta"]["version"],
        "golden_path": str(golden_path),
        "golden_sha256": sha256_of(golden_path),
        "experiment": args.experiment,
        "split_filter": args.split,
        "warmup": 0,
        "timing_schema": 1,
        "git_commit": commit, "git_dirty": dirty,
        "cases_total": len(data["cases"]), "cases_run": len(records),
        "skipped_gaps": args.skip_gaps,
        "user_id": args.user_id,
        "user_id_note": "评测写入的会话与消息只属于该账号；换账号跑前后两份报告仍可比"
                        "（该字段不参与 --compare 守卫）",
        "unverified_ids": [r["id"] for r in records if r.get("verified") is False],
        "unverified_note": "前置未满足的用例按『未通过』计入分母，不做排除",
        "excluded": [{"id": c["id"], "reason": "manual 不计分"}
                     for c in data["cases"] if c.get("expect_action") == "manual"],
        "repeat": max((r["repeat"]["runs"] for r in records), default=1) or 1,
        "has_errors": any(r["error"] for r in records),
        "n_error": sum(1 for r in records if r["error"]),
        "has_errors_note": "请求失败的题不从任何分母里剔除，判定字段显式记 False/0；"
                           "has_errors=true 时同一份报告内的比率指标需按 error_rate 判断误差上界",
        "started_at": now,
        "finished_at": now,
        "replayed_at": now,
        "replay_note": "本报告由 case 记录回放判分产出：耗时字段(clientMs/timings)原样来自记录，"
                       "不是本次重测；base_url 为空正因未发请求",
    }
    payload = build_payload(records, summary, modes, mode, answer_detail(records), provenance)

    print(f"case 记录 {recs_path}  sha256={provenance['cases_sha256']}")
    print(f"评测集 {data['meta']['name']} {data['meta']['version']}  "
          f"sha256={provenance['golden_sha256']}")
    print(f"判分 {len(records)} 条 ｜ 观测模式 {mode} ｜ 本次未发任何请求")
    print("\n=== 队A（计分） ===")
    for k, v in summary["A"].items():
        if k not in ("answer", "latency"):
            print(f"  {k:<26} {v}")
    print(f"  answer.applicable        {summary['A']['answer']['applicable']}"
          f"  {summary['A']['answer']['reason'] or ''}")
    for k, v in summary["A"]["answer"].items():
        if k not in ("applicable", "reason"):
            print(f"  {k:<26} {v}")
    if summary["zero_coverage_metrics"]:
        print("\n=== 分母为 0 / 覆盖率 0 的指标（null 不等于 0，不要读成零缺陷） ===")
        for k in summary["zero_coverage_metrics"]:
            print(f"  {k}")

    if args.out:
        out = Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"\n报告已写入 {out}（{len(records)} 条全量落盘）")
    return 0


# ---------------------------------------------------------------- 主流程

def main():
    ap = argparse.ArgumentParser(description="政策问答评测跑分器 v2")
    ap.add_argument("--base", default=DEFAULT_BASE, help=f"后端地址，默认 {DEFAULT_BASE}")
    ap.add_argument("--out", help="报告输出路径（JSON）")
    ap.add_argument("--golden", default=str(GOLDEN),
                    help="评测集路径，默认 v3；历史 v2 用 --golden golden-set.json")
    ap.add_argument("--experiment", default=None, help="实验标签，如 E5；写入 provenance，便于耗时矩阵归组")
    ap.add_argument("--split", choices=("dev", "heldout"), help="只跑某一 split；默认全跑")
    ap.add_argument("--warmup", type=int, default=0, help="正式计时前的预热请求数，默认 0，预热结果不落分")
    ap.add_argument("--dry-run", action="store_true", help="只做静态校验并打印口径，不发请求")
    ap.add_argument("--skip-gaps", action="store_true", help="只跑队A，跳过队B（默认都跑）")
    ap.add_argument("--repeat", type=int, default=1, help="同题重复跑次数，用于量化输出不稳定性和耗时分布")
    ap.add_argument("--user-id", type=int, default=EVAL_USER_ID,
                    help=f"X-User-Id，默认 {EVAL_USER_ID}（专用评测账号，避免污染真实用户会话）")
    ap.add_argument("--compare", nargs=2, metavar=("A", "B"), help="对比两份报告，口径不一致则拒比")
    ap.add_argument("--from-cases", metavar="CASES_JSON",
                    help="只判分不发请求：读一份 case 记录（每题的原始观测，不含已算指标），"
                         "走与实跑完全相同的判分函数，输出同构报告。需配合 --golden（默认 v3）")
    args = ap.parse_args()

    if args.compare:
        return compare(*args.compare)

    if args.from_cases:
        return run_from_cases(args)

    golden_path = Path(args.golden)
    data = load_json(golden_path)
    cases = data["cases"]
    active = [
        c for c in cases
        if not (args.skip_gaps and c.get("post_fix"))
        and (not args.split or (c.get("split") or "dev") == args.split)
    ]
    n_a = sum(1 for c in active if not c.get("post_fix"))
    n_b = len(active) - n_a
    commit, dirty = git_state()

    print(f"评测集 {data['meta']['name']} {data['meta']['version']}  "
          f"sha256={sha256_of(golden_path)}  代码={commit}{'-dirty' if dirty else ''}")
    print(f"用例 {len(cases)} 条 ｜ 队A {n_a}（计分）｜ 队B {n_b}（照跑不计分）"
          f"{'  ← --skip-gaps' if args.skip_gaps else ''}")
    print(f"分类 {dict(Counter(c['cat'] for c in cases))}")
    print(f"变体 {dict(Counter(c.get('variant') for c in cases if c.get('variant')))} ｜ "
          f"难度 {dict(Counter(c.get('difficulty') for c in cases))}")
    print(f"split {dict(Counter(c.get('split') or 'dev' for c in active))}"
          f"{'（只跑 ' + args.split + '）' if args.split else ''} ｜ "
          f"tags {dict(Counter(t for c in active for t in (c.get('tags') or [])))}")
    print(f"禁入覆盖 {sum(1 for c in active if c.get('forbid_policy_contains'))}/{len(active)} 条"
          f"（未配置的题不参与跨域统计）")
    print(f"精确禁入覆盖 {sum(1 for c in active if c.get('forbid_sources'))}/{len(active)} 条"
          f"（共 {sum(len(c.get('forbid_sources') or []) for c in active)} 条禁入条款；"
          f"未配置的题上 forbidden_source_hits 给 null，不是 0）")
    un_cases = [c for c in active if (c.get("precondition") or {}).get("satisfied") is not True
                and c.get("precondition")]
    print(f"未验证 {len(un_cases)} 条"
          f"{'：' + ','.join(c['id'] for c in un_cases) if un_cases else ''}"
          f"{'  ← 前置未满足，将按不通过计入分母' if un_cases else ''}")
    print(f"评测账号 X-User-Id={args.user_id}"
          f"{'（默认专用账号，会话不落在真实用户名下）' if args.user_id == EVAL_USER_ID else '（自定义）'}")

    errs = validate_cases(data)
    if errs:
        print(f"\n静态校验失败（{len(errs)} 处）：")
        for e in errs:
            print("  -", e)
        return 1
    print("\n静态校验通过。")
    formal_requests = len(active) * max(1, args.repeat)
    print(f"预计请求数 {formal_requests} 次"
          f"（{len(active)} 题 × {max(1, args.repeat)} 次）"
          + (f" + 预热 {max(0, args.warmup)} 次" if args.warmup else ""))

    if args.dry_run:
        print("\n本次将输出的指标口径：")
        for k, v in DEFINITIONS.items():
            print(f"  {k:<24} {v}")
        print("\ndry-run：未发任何请求。")
        return 0

    # 预热只为了把模型/连接/缓存拉到稳态；结果不进入分数与耗时统计。
    warmup = max(0, args.warmup)
    if warmup and active:
        print(f"\n预热 {warmup} 次（结果丢弃，不参与统计）")
        for i in range(warmup):
            case = active[i % len(active)]
            _attempt(args.base, split_followup(case["q"]), args.user_id)
            print(f"  warmup {i + 1}/{warmup} {case['id']}")

    started = time.strftime("%Y-%m-%d %H:%M:%S")
    records = []
    for n, case in enumerate(active, 1):
        rec = eval_case(args.base, case, args.user_id, args.repeat)
        records.append(rec)
        if rec["error"]:
            flag = "ERR  "
        elif rec["verified"] is False:
            flag = "UNVER"
        elif case.get("post_fix"):
            flag = "GAP  "
        elif rec["failure_reason"] == "pass":
            flag = "OK   "
        else:
            flag = "MISS "
        print(f"[{n:02d}/{len(active)}] {flag} {case['id']:<5} {rec['failure_reason']:<18} "
              f"{case['q'][:30]}")
        if rec["error"]:
            print(f"        {rec['error']}")

    summary, modes, mode = finalize_summary(records)

    print("\n=== 队A 现有能力（计分，基线看这里） ===")
    for k, v in summary["A"].items():
        if k not in ("answer", "latency"):
            print(f"  {k:<26} {v}")
    print(f"  answer.applicable        {summary['A']['answer']['applicable']}"
          f"  {summary['A']['answer']['reason'] or ''}")
    for k, v in summary["A"]["answer"].items():
        if k not in ("applicable", "reason"):
            print(f"  {k:<26} {v}")

    lat = summary["A"].get("latency") or {}
    if lat.get("n_attempts"):
        print("\n=== 队A 耗时（attempt 口径） ===")
        for label, key in (("client attempted", "client_attempted"),
                           ("client success", "client_success"),
                           ("server chat", "server_chat_success"),
                           ("retrieval", "retrieval_success")):
            s = lat.get(key) or {}
            print(f"  {label:<18} n={s.get('n'):<3} p50={s.get('p50')} p90={s.get('p90')} "
                  f"p95={s.get('p95')} max={s.get('max')}")
        print(f"  attempts={lat.get('n_attempts')} success={lat.get('n_success')} "
              f"timeout={lat.get('n_timeout')} error={lat.get('n_error')}")
        for label, key in (("by mode", "by_mode"), ("by gate", "by_gate"),
                           ("by rerank", "by_rerank")):
            parts = []
            for name, row in (lat.get(key) or {}).items():
                stats = row.get("client_success") or {}
                parts.append(f"{name}:p50={stats.get('p50')},p95={stats.get('p95')},n={row.get('n_attempts')}")
            print(f"  {label:<18} {' | '.join(parts)}")

    print(f"\n=== 队B 已知缺口（不计分） n={summary['B']['n_cases']} ===")
    for r in records:
        if r["cohort"] == "B":
            print(f"  {r['id']:<5} {(r.get('gap_reason') or '-'):<14} {r['failure_reason']:<18} {r['q'][:26]}")

    un = [r for r in records if r.get("verified") is False]
    if un:
        print(f"\n=== 未验证（{len(un)} 条，按『未通过』计入分母） ===")
        for r in un:
            print(f"  {r['id']:<5} 前置未满足：{r['unverified_reason']}")
            print(f"        降级下的观测为 {r['observed_failure_reason']}，"
                  f"不构成该断言的证据，故记 not_verified")

    print("\n=== 按变体（仅 recall 题） ===")
    for k, v in summary["by_variant"].items():
        print(f"  {k:<12} n={v['n']:<3} recall_any={v['recall_any']} top1={v['top1_accuracy']}")
    print("=== 按难度 ===")
    for k, v in summary["by_difficulty"].items():
        print(f"  {k:<12} n={v['n']:<3} recall_any={v['recall_any']} top1={v['top1_accuracy']}")
    print("=== 按 split ===")
    for k, v in summary["by_split"].items():
        print(f"  {k:<12} n={v['n']:<3} recall_any={v['recall_any']} top1={v['top1_accuracy']}")
    if summary["by_tag"]:
        print("=== 按 tag（可多选） ===")
        for k, v in summary["by_tag"].items():
            print(f"  {k:<28} n={v['n']:<3} recall_any={v['recall_any']} "
                  f"top1={v['top1_accuracy']} forbidden={v['forbidden_source_hits']}")
    print("=== 失败原因分布 ===")
    for k, v in sorted(summary["failure_reasons"].items(), key=lambda x: -x[1]):
        print(f"  {k:<20} {v}")
    if summary["failure_secondary_top"]:
        print("=== 失败次要标签（可叠加，只报 top5） ===")
        for k, v in summary["failure_secondary_top"].items():
            print(f"  {k:<20} {v}")
    if summary["zero_coverage_metrics"]:
        print("=== 分母为 0 / 覆盖率 0 的指标（null 不等于 0，不要读成零缺陷） ===")
        for k in summary["zero_coverage_metrics"]:
            print(f"  {k}")

    # ---- 答案层明细 ----
    # records[].answer 一直有值，但报告层从不打印，导致"答了什么"在评审时完全不可见。
    mode_dist, llm_used, answer_rows = answer_detail(records)

    print("=== 答案模式分布（mode 来自响应体，deepseek/demo-fallback/no-hit 必须可分辨） ===")
    for k, v in sorted(mode_dist.items(), key=lambda x: -x[1]):
        print(f"  {k:<16} {v}")
    print("  llm_used =", str(llm_used).lower()
          + ("" if llm_used else "  ← 未调用 LLM：answer_chars / expect_fields_hit 只反映条款原文拼接，不反映生成能力"))
    print("=== 逐题答案明细（payload 存前 300 字，此处截 40 字） ===")
    for a in answer_rows:
        if a["error"]:
            tag = "ERR"
        elif a["mode"] == "deepseek":
            tag = "deepseek"
        else:
            tag = a["mode"] or "-"
        preview = a["answer_preview"][:40].replace("\r", " ").replace("\n", " ")
        print(f"  {a['id']:<5} {tag:<14} chars={a['answer_chars']:<5} "
              f"src={a['sources_count']:<2} {preview}")

    provenance = {
        "mode": mode, "modes_seen": modes,
        "mode_source": "从响应体的 mode 字段观测，非请求参数",
        "base_url": args.base,
        "golden_version": data["meta"]["version"],
        "golden_path": str(golden_path),
        "golden_sha256": sha256_of(golden_path),
        "experiment": args.experiment,
        "split_filter": args.split,
        "warmup": max(0, args.warmup),
        "timing_schema": 1,
        "git_commit": commit, "git_dirty": dirty,
        "cases_total": len(cases), "cases_run": len(records),
        "skipped_gaps": args.skip_gaps,
        "user_id": args.user_id,
        "user_id_note": "评测写入的会话与消息只属于该账号；换账号跑前后两份报告仍可比"
                        "（该字段不参与 --compare 守卫）",
        "unverified_ids": [r["id"] for r in records if r.get("verified") is False],
        "unverified_note": "前置未满足的用例按『未通过』计入分母，不做排除",
        "excluded": [{"id": c["id"], "reason": "manual 不计分"}
                     for c in cases if c.get("expect_action") == "manual"],
        "repeat": max(1, args.repeat),
        "has_errors": any(r["error"] for r in records),
        "n_error": sum(1 for r in records if r["error"]),
        "has_errors_note": "请求失败的题不从任何分母里剔除，判定字段显式记 False/0；"
                           "has_errors=true 时同一份报告内的比率指标需按 error_rate 判断误差上界",
        "started_at": started,
        "finished_at": time.strftime("%Y-%m-%d %H:%M:%S"),
    }
    payload = build_payload(records, summary, modes, mode,
                            (mode_dist, llm_used, answer_rows), provenance)
    if args.out:
        out = Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"\n报告已写入 {out}（{len(records)} 条全量落盘）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
