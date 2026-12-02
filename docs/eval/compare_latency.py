#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
逐题耗时矩阵：对比 E1–E6（或任意 run-*.json）的客户端耗时。

只读 run_eval.py 产出的 JSON；不请求服务、不改数据。
用法：
    python compare_latency.py E1=run-e1.json E5=run-e5.json E6=run-e6.json
    python compare_latency.py --baseline E5 --threshold-ms 100 E5=... E6=...
    python compare_latency.py --out latency-matrix.json E1=... E5=... E6=...

口径：
- 每题取成功 attempt 的 clientMs 中位数；未成功的 attempt 只计入错误数，不伪造耗时。
- 汇总同时给出按全部 attempt 的客户端耗时，超时/失败按实际等待时间计入。
- 这是性能对比，不替代 run_eval.py --compare 的质量/口径守卫。
"""
import argparse
import json
from collections import defaultdict
from pathlib import Path


def load_json(path):
    with Path(path).open(encoding="utf-8") as f:
        return json.load(f)


def percentile(values, p):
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


def stats(values):
    vals = [float(v) for v in values if isinstance(v, (int, float))]
    if not vals:
        return {"n": 0, "p50": None, "p90": None, "p95": None, "max": None}
    return {
        "n": len(vals),
        "p50": percentile(vals, 0.50),
        "p90": percentile(vals, 0.90),
        "p95": percentile(vals, 0.95),
        "max": round(max(vals), 3),
    }


def attempts_of(record):
    return record.get("attempts") or []


def load_run(label, path):
    payload = load_json(path)
    if not label:
        label = (payload.get("provenance") or {}).get("experiment") or Path(path).stem
    per_case = {}
    all_attempts = []
    errors = 0
    for rec in payload.get("records") or []:
        attempts = attempts_of(rec)
        all_attempts.extend(attempts)
        ok = [a.get("clientMs") for a in attempts if a.get("status") == "success"]
        errors += sum(1 for a in attempts if a.get("status") != "success")
        per_case[rec.get("id")] = stats(ok)
    return {
        "label": label,
        "path": str(path),
        "provenance": payload.get("provenance") or {},
        "cases": per_case,
        "summary": {
            **stats([a.get("clientMs") for a in all_attempts]),
            "n_attempts": len(all_attempts),
            "n_errors": errors,
        },
    }


def fmt(v):
    return "-" if v is None else f"{v:.0f}" if isinstance(v, (int, float)) else str(v)


def main():
    ap = argparse.ArgumentParser(description="逐题耗时矩阵")
    ap.add_argument("runs", nargs="+", help="LABEL=path 或 path；LABEL 可省略，从 provenance.experiment 推断")
    ap.add_argument("--baseline", help="基线实验标签；默认第一组")
    ap.add_argument("--threshold-ms", type=float, default=100.0,
                    help="判定相对基线回归的阈值（毫秒），默认 100")
    ap.add_argument("--out", help="可选：将矩阵写入 JSON")
    args = ap.parse_args()

    runs = []
    for item in args.runs:
        if "=" in item:
            label, path = item.split("=", 1)
        else:
            label, path = None, item
        runs.append(load_run(label, path))
    if not runs:
        return 1

    labels = [r["label"] for r in runs]
    baseline = args.baseline or labels[0]
    if baseline not in labels:
        print(f"基线 {baseline} 不在输入中：{labels}")
        return 2
    base = runs[labels.index(baseline)]

    print("=== 汇总（client ms） ===")
    print("case_*：先算每题成功 attempt 的 p50，再汇总这些题值；attempt_*：全部 attempt 原始耗时")
    header = (f"{'run':<8}{'cases':>6}{'case_p50':>10}{'case_p95':>10}"
              f"{'att_p50':>10}{'att_p95':>10}{'att_max':>10}{'errors':>8}")
    print(header)
    for run in runs:
        vals = [c["p50"] for c in run["cases"].values() if c["p50"] is not None]
        case_stats = stats(vals)
        att = run["summary"]
        print(f"{run['label']:<8}{case_stats['n']:>6}{fmt(case_stats['p50']):>10}"
              f"{fmt(case_stats['p95']):>10}{fmt(att['p50']):>10}{fmt(att['p95']):>10}"
              f"{fmt(att['max']):>10}{att['n_errors']:>8}")

    case_ids = sorted({cid for run in runs for cid in run["cases"]})
    print(f"\n=== 逐题 p50（ms，基线 {baseline}；Δ 为相对基线） ===")
    base_cols = [baseline]
    for label in labels:
        if label != baseline and label not in base_cols:
            base_cols.append(label)
    head = f"{'case':<8}" + "".join(f"{lab:>10}" for lab in base_cols)
    if baseline in base_cols:
        head += "".join(f"{'Δ' + lab:>11}" for lab in base_cols if lab != baseline)
    print(head)
    regressions = defaultdict(int)
    improved = defaultdict(int)
    for cid in case_ids:
        vals = {run["label"]: run["cases"].get(cid, {}).get("p50") for run in runs}
        base_v = vals.get(baseline)
        line = f"{cid:<8}" + "".join(f"{fmt(vals.get(lab)):>10}" for lab in base_cols)
        for lab in base_cols:
            if lab == baseline:
                continue
            v = vals.get(lab)
            if base_v is None or v is None:
                line += f"{'-':>11}"
            else:
                delta = round(v - base_v, 3)
                line += f"{delta:>+11.0f}"
                if delta >= args.threshold_ms:
                    regressions[lab] += 1
                elif delta <= -args.threshold_ms:
                    improved[lab] += 1
        print(line)

    print("\n=== 相对基线变化题数 ===")
    for lab in labels:
        if lab == baseline:
            continue
        print(f"{lab}: 变慢 >= {args.threshold_ms:.0f}ms {regressions[lab]} 题；"
              f"变快 >= {args.threshold_ms:.0f}ms {improved[lab]} 题")

    if args.out:
        payload = {
            "baseline": baseline,
            "threshold_ms": args.threshold_ms,
            "runs": runs,
            "regressions": dict(regressions),
            "improvements": dict(improved),
        }
        Path(args.out).write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"\n矩阵已写入 {args.out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
