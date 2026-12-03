#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 Java 单测可直接吃的黄金期望值（不依赖 Python 运行时）。

    python docs/eval/fixtures/gen_expected.py

产出：
    docs/eval/fixtures/expected/edge-cases.expected.json
    docs/eval/fixtures/expected/sample-cases-3.expected.json

为什么要生成而不是手写：
    手写的期望值等价于"把作者当时的理解固化成断言"。一旦理解偏了，断言与实现
    一起错、互相印证，测试永远是绿的。这里的每一个值都由 run_eval.py 的判分
    函数真实算出——**它是 oracle，不是第二份实现**。

为什么排除耗时：
    Java 侧的时间来自真实观测，与 fixture 里写死的假时间不可能相等。把耗时放进
    期望值，只有两种结局：测试永远红，或者有人开始放宽比较。所以显式排除，
    并且把排除的键一条条列在 _excluded 里——**排除必须有名单，不能靠"大概不算"**。

参与排除的规则（不逐键列，因为是形状规则）：
    latency 统计块 {"n","mean","p50","p90","p95","max"} 只保留 n。
    n 是计数、确定性可比；mean/p50/p90/p95/max 是时间，排除。
"""
import importlib.util
import json
import sys
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
EVAL_DIR = HERE.parent
OUT_DIR = HERE / "expected"
GOLDEN = EVAL_DIR / "golden-set-v3.json"

FIXTURES = ("edge-cases.json", "sample-cases-3.json", "empty-coverage-cases.json")

# 只给这一份加 synthetic（golden 里没有、只能用纯数据表达的分支）
SYNTHETIC_FOR = "edge-cases.json"

# 逐键排除的东西（形状规则排除的不在此列，见模块 docstring）
EXCLUDED = {
    "records[].clientMs": "客户端耗时。Java 侧来自真实 HTTP 观测，与 fixture 假时间不可能相等",
    "records[].timings": "服务端分段耗时，同上",
    "records[].attempts": "采集侧透传的观测原样（内含 clientMs / serverTimings），不是判分产出；"
                          "其计数后果已由 summary_a.latency.*.n 覆盖",
    "records[].repeat.client_ms_values": "耗时序列，同 records[].clientMs",
    "records[].sources": "输入回显。其可判定后果已由 sources_returned / sources_distinct / "
                         "duplicate_count / top1 / polluted / forbidden_hits 覆盖",
    "records[].answer": "输入回显。全文是否完整已由 field_hits 与 invalid_citations 间接锁定"
                        "（实测见 check_answer_truncation.py：截断会让这两项同时变）",
    "summary_a.latency.*.{mean,p50,p90,p95,max}": "分位数与均值是时间，排除；同块内的 n 保留",
    "provenance": "运行环境相关（git_commit / 时间戳 / base_url），不属于判分口径",
}

STATS_KEYS = {"n", "mean", "p50", "p90", "p95", "max"}


def load_run_eval():
    spec = importlib.util.spec_from_file_location("run_eval", EVAL_DIR / "run_eval.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def prune_latency(node):
    """latency 统计块只留 n。递归处理 by_mode / by_gate / ... 里的每个块。"""
    if isinstance(node, dict):
        if set(node) == STATS_KEYS:
            return {"n": node["n"]}
        return {k: prune_latency(v) for k, v in node.items()}
    if isinstance(node, list):
        return [prune_latency(x) for x in node]
    return node


def prune_record(rec):
    out = {k: v for k, v in rec.items()
           if k not in ("clientMs", "timings", "attempts", "sources", "answer")}
    rep = dict(out.get("repeat") or {})
    rep.pop("client_ms_values", None)
    if isinstance(rep.get("client_ms"), dict):
        rep["client_ms"] = {"n": rep["client_ms"].get("n")}
    out["repeat"] = rep
    return out


def judge_fixture(re, fixture_path, by_id):
    raw = json.loads(fixture_path.read_text(encoding="utf-8"))
    items = raw["cases"] if isinstance(raw, dict) else raw
    records = []
    for it in items:
        case = by_id[it["id"]]
        runs = [re._norm_attempt(r, it["id"]) for r in it["runs"]]
        ok = [r for r in runs if not r["error"]]
        records.append(re.judge_case(case, ok[-1] if ok else runs[-1], runs))
    summary = re.finalize_summary(records)[0]["A"]
    return raw, items, records, summary


def synthetic_cases(re, by_id):
    """golden 里没有、只能用合成用例覆盖的两个分支。以纯数据形式给 Java 侧。"""
    out = []

    manual_case = {"id": "__MANUAL__", "cat": "matrix", "q": "人工确认题",
                   "expect_action": "manual", "expect_sources": []}
    manual_obs = {"sources": [], "answer": "人工确认", "mode": "deepseek"}
    runs = [re._norm_attempt(manual_obs, "manual")]
    out.append({
        "_branch": "manual：人工确认题不计分",
        "_verifies": (
            "failure_reason 必须是 'manual'，且 refused 必须是 null 而不是 false"
            "（manual 分支不判拒答——这条专验『装箱类型』）；聚合时必须被 _scored 排除、"
            "不进任何分母。把 refused 写成原始 boolean、或把 manual 从 _scored 的排除条件里去掉，"
            "都会让本项变红。"
        ),
        "case": manual_case,
        "observation": manual_obs,
        "expected": prune_record(re.judge_case(manual_case, runs[-1], runs)),
    })

    pre_case = json.loads(json.dumps(by_id["Q09A"]))
    pre_case["precondition"] = {"satisfied": False, "desc": "语料未重建，观测不可作证据"}
    pre_obs = {"sources": [{"policy": "资源性资产租赁管理办法", "clauseNo": "第二条",
                            "content": "资源性资产单次租赁期限不得超过五年。"}],
               "answer": "依据第二条。", "mode": "deepseek"}
    runs = [re._norm_attempt(pre_obs, "precondition")]
    out.append({
        "_branch": "precondition.satisfied=false：前置未满足按不通过计",
        "_verifies": (
            "failure_reason 被覆盖成 'not_verified'、verified=false、"
            "observed_failure_reason 保留覆写前的 'pass'（这是唯一能回答『不降级的话这题会不会过』的字段）、"
            "recall_all / zero_sources / mrr_at_5 被清零；且该题必须留在分母里（测不了≠通过，也不等于中性态）。"
            "把阶段 6 的执行位置挪到 failure_secondary 之后、或覆盖 failure_reason 时不先存旧值，"
            "都会让本项变红。"
        ),
        "case": pre_case,
        "observation": pre_obs,
        "expected": prune_record(re.judge_case(pre_case, runs[-1], runs)),
    })
    return out


def main():
    re = load_run_eval()
    golden_raw = json.loads(GOLDEN.read_text(encoding="utf-8"))
    by_id = {c["id"]: c for c in golden_raw["cases"]}
    golden_sha = re.sha256_of(GOLDEN)
    OUT_DIR.mkdir(parents=True, exist_ok=True)

    for fname in FIXTURES:
        fixture_path = HERE / fname
        raw, items, records, summary = judge_fixture(re, fixture_path, by_id)

        payload = {
            "_generated_by": "docs/eval/fixtures/gen_expected.py",
            "_generated_at": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
            "_source_cases": str(fixture_path.relative_to(EVAL_DIR.parent.parent)),
            "_source_golden": "docs/eval/golden-set-v3.json",
            "_golden_sha256": golden_sha,
            "_cases_sha256": re.sha256_of(fixture_path),
            "_case_count": len(records),
            "_contract": (
                "expected 里出现的键，Java 判分输出必须逐键相等；expected 里没有的键不约束。"
                "这条契约让『排除耗时』能靠删键实现，而不需要 Java 侧也学会排除。"
            ),
            "_compare_rules": (
                "null 与 false 必须判为不同；bool 与非 bool 必须判为不同；数值容差 1e-9；"
                "列表顺序敏感。参考 docs/eval/fixtures/diff_reports.py 的 cmp()。"
            ),
            "_excluded": EXCLUDED,
            "_excluded_shape_rule": (
                "latency 统计块 {\"n\",\"mean\",\"p50\",\"p90\",\"p95\",\"max\"} 只保留 n；"
                "mean/p50/p90/p95/max 是时间，排除"
            ),
            "summary_a": prune_latency(summary),
            "records": [prune_record(r) for r in records],
        }
        if fname == SYNTHETIC_FOR:
            payload["_fixture_branches"] = raw.get("_branches")
            payload["synthetic"] = synthetic_cases(re, by_id)

        out = OUT_DIR / f"{fixture_path.stem}.expected.json"
        out.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        n_keys = len(json.dumps(payload["summary_a"]))
        print(f"写入 {out.relative_to(EVAL_DIR.parent.parent)}  "
              f"records={len(payload['records'])}  summary_a={n_keys}B  "
              f"golden={golden_sha}  cases={payload['_cases_sha256']}")

    print("\n重新生成的触发条件见 docs/eval/fixtures/expected/README.md")
    return 0


if __name__ == "__main__":
    sys.exit(main())
