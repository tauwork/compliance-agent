#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""只判分模式的等价性 + 预期值冒烟检查。

两件事一起验，缺一不可：

  1. 等价性：live 入口 eval_case() 与回放入口 judge_case() 对同一份观测，
     必须产出逐字节相同的记录。（把 HTTP 采集 _attempt 换成返回 fixture 观测，
     其余一律走真实代码路径——被替换的只有"从哪拿观测"。）

  2. 预期值：FIXTURES 里每一份 json 的每条用例都用 _expect 标注了手算预期，逐条断言。
     预期值是手算的，不是从输出抄回来的——否则这个检查只是把 bug 固化成基准。
     文件顶部的 _expect_report 对手算的聚合值做同样的断言。
     目前三份：sample-cases-3（正向）、edge-cases（边界/成对禁源样本）、
     empty-coverage-cases（零覆盖，专管 null 不是 0）。

另有两类用例不在 golden 里，只能用内存合成（它们验的是 judge_case 的分支，
不经过 run_from_cases，所以不进任何报告）：
  - manual：不进分母
  - precondition.satisfied=false：降级输出必须记 not_verified，且判不通过

用法：python docs/eval/fixtures/check_replay_parity.py
退出码 0 = 全部通过；非 0 = 有漂移，打印每一处差异。
"""
import importlib.util
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
RUN_EVAL = HERE.parent / "run_eval.py"

spec = importlib.util.spec_from_file_location("run_eval", RUN_EVAL)
re = importlib.util.module_from_spec(spec)
spec.loader.exec_module(re)

golden = json.loads((HERE.parent / "golden-set-v3.json").read_text(encoding="utf-8"))
BY_ID = {c["id"]: c for c in golden["cases"]}

FIXTURES = ["sample-cases-3.json", "edge-cases.json", "empty-coverage-cases.json"]

QUEUE = []


def fake_attempt(base, turns, user_id):
    """采集替身：按顺序吐出 fixture 观测，形状与 _attempt() 返回值一致。"""
    if not QUEUE:
        raise AssertionError("采集替身被多调用了一次：runs 数与 repeat 不一致")
    return QUEUE.pop(0)


FAILS = []


def fail(msg):
    FAILS.append(msg)
    print(f"  ✗ {msg}")


def judge(case, runs_raw, where):
    runs = [re._norm_attempt(r, where) for r in runs_raw]
    ok = [r for r in runs if not r["error"]]
    primary = ok[-1] if ok else runs[-1]
    return re.judge_case(case, primary, runs), runs


def dig(node, dotted):
    for part in dotted.split("."):
        node = (node or {}).get(part) if isinstance(node, dict) else None
    return node


def main():
    re._attempt = fake_attempt

    for fname in FIXTURES:
        raw = json.loads((HERE / fname).read_text(encoding="utf-8"))
        items = raw["cases"] if isinstance(raw, dict) else raw
        print(f"\n=== {fname}（{len(items)} 条）===")
        replay_records, live_records = [], []

        # ---- 1) 等价性：回放入口 vs live 入口 ----
        for item in items:
            cid, case = item["id"], BY_ID[item["id"]]
            rep, _runs = judge(case, item["runs"], cid)
            replay_records.append(rep)

            QUEUE[:] = [re._norm_attempt(r, cid) for r in item["runs"]]
            live = re.eval_case("http://replay.invalid", case, 9001, len(item["runs"]))
            if QUEUE:
                fail(f"{cid}: 观测未被消费完，repeat 与 runs 数不符")
            live_records.append(live)

            if json.dumps(live, ensure_ascii=False, sort_keys=True) != \
               json.dumps(rep, ensure_ascii=False, sort_keys=True):
                differ = [k for k in sorted(set(live) | set(rep)) if live.get(k) != rep.get(k)]
                fail(f"{cid}: live 与回放不一致，差异字段 {differ}")
            else:
                print(f"  [等价] {cid:<6} failure_reason={rep['failure_reason']}")

        # ---- 2) 预期值：手算值 vs 实现 ----
        for item, rec in zip(items, replay_records):
            exp = item.get("_expect") or {}
            for k, want in exp.items():
                got = len(rec.get("answer") or "") if k == "answer_chars" else rec.get(k)
                if got != want:
                    fail(f"{item['id']}.{k}: 期望 {want!r}，实际 {got!r}")
            if exp:
                print(f"  [预期] {item['id']:<6} {len(exp)} 项断言通过")

        # ---- 3) 聚合层：summary 必须与 live 完全一致，且符合 _expect_report ----
        s_live, m_live, mode_live = re.finalize_summary(live_records)
        s_rep, m_rep, mode_rep = re.finalize_summary(replay_records)
        if json.dumps([s_live, m_live, mode_live], sort_keys=True) != \
           json.dumps([s_rep, m_rep, mode_rep], sort_keys=True):
            fail(f"{fname}: summary 聚合块不一致")
        else:
            print(f"  [等价] summary.A 与观测模式 {mode_live}")

        expect_report = raw.get("_expect_report") if isinstance(raw, dict) else None
        if expect_report:
            for k, want in expect_report.items():
                got = dig(s_rep["A"], k)
                if got != want:
                    fail(f"{fname}.{k}: 期望 {want!r}，实际 {got!r}")
            print(f"  [预期] 聚合层 {len(expect_report)} 项断言通过")

    # ---- 4) 合成用例：golden 里没有的分支 ----
    print("\n=== 合成用例（不在 golden 内，只验 judge_case 分支）===")

    manual_case = {"id": "__MANUAL__", "cat": "matrix", "q": "人工确认题",
                   "expect_action": "manual", "expect_sources": []}
    rec_manual, _ = judge(manual_case,
                          [{"sources": [], "answer": "人工确认", "mode": "deepseek"}], "manual")
    if rec_manual["failure_reason"] != "manual":
        fail(f"manual: failure_reason 期望 'manual'，实际 {rec_manual['failure_reason']!r}")
    elif len(re._scored([rec_manual])) != 0:
        fail("manual: 必须被 _scored 排除，否则人工确认题会污染分母")
    else:
        print("  [预期] manual 分支：failure_reason=manual 且不进分母")

    pre_case = json.loads(json.dumps(BY_ID["Q09A"]))
    pre_case["precondition"] = {"satisfied": False, "desc": "语料未重建，观测不可作证据"}
    rec_pre, _ = judge(pre_case,
                       [{"sources": [{"policy": "资源性资产租赁管理办法", "clauseNo": "第二条",
                                      "content": "资源性资产单次租赁期限不得超过五年。"}],
                         "answer": "依据第二条。", "mode": "deepseek"}], "precondition")
    checks = {
        "failure_reason": "not_verified",
        "verified": False,
        "unverified_reason": "语料未重建，观测不可作证据",
        "observed_failure_reason": "pass",     # 降级下的真实观测被保留，供排查
        "recall_all": False, "zero_sources": False, "mrr_at_5": 0.0,
    }
    bad = [f"{k}={rec_pre.get(k)!r}(期望 {v!r})" for k, v in checks.items()
           if rec_pre.get(k) != v]
    if bad:
        fail("precondition.satisfied=false: " + "; ".join(bad))
    elif len(re._scored([rec_pre])) != 1:
        fail("precondition: 未验证题必须留在分母里（测不了≠通过，也不等于中性态）")
    else:
        print("  [预期] precondition 分支：not_verified + 留在分母 + 保留 observed_failure_reason")

    print()
    if FAILS:
        print(f"结论：{len(FAILS)} 处失败，不得用回放结果替代实跑基线。")
        return 1
    print("结论：等价性与预期值全部通过。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
