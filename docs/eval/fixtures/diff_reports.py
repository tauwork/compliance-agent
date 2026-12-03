#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""判分对账：Python 基准报告 vs Java 实现报告，逐字段比。

用法：
    python docs/eval/fixtures/diff_reports.py <python-report.json> <java-report.json>
    python docs/eval/fixtures/diff_reports.py --no-self-test a.json b.json

比什么：
  1. `summary.A` 的**全部键**（含嵌套的 answer / latency / by_* 分组，展平成点号路径）
  2. 每条 record 的 15 个判定字段
  3. record 的 id 集合（多一条少一条都算 FAIL）

相等规则（这是本脚本的地基，改之前先读完）：
  - 两边都是 None            → 相等
  - 一边 None 一边有值        → **FAIL**（`null` 与 `false` 是两件事：不适用 vs 不通过）
  - 一边 bool 一边非 bool     → **FAIL**（`True` 与 `1`、`False` 与 `0` 不许互通）
  - 两边都是数值（非 bool）   → |a-b| <= 1e-9 视为相等
      · 容差取 1e-9 而不是 0.01：产出侧已经 round 到 3/4 位，对账侧不该再放宽
      · int 与 float 互认（`1` 与 `1.0` 相等）——JSON 序列化会让同一数值在两侧
        变成不同类型，卡这一层只会制造假 FAIL。真正要卡的是 bool ↔ number。
  - 字符串 / 列表 / 字典      → 递归比
  - 列表顺序敏感              → `sources` 的顺序就是排名，顺序不同即 FAIL

退出码：全 PASS = 0；任何 FAIL = 1；文件/结构错误 = 2。

自检：默认先跑一次 None vs False 的假数据，确认这套比较抓得住它。
       抓不住就直接 exit 1 —— 因为"对账通过"若建立在宽松比较上，比不对账更危险。
"""
import json
import math
import sys
from pathlib import Path

RECORD_FIELDS = (
    "failure_reason", "recall_any", "recall_all", "top1_hit",
    "hit_at_1", "hit_at_3", "hit_at_5", "mrr_at_5", "ndcg_at_5",
    "polluted", "forbidden_hits", "citations", "invalid_citations",
    "field_hits", "failure_secondary",
)

FLOAT_TOL = 1e-9


def is_num(v):
    """数值但不含 bool。bool 是 int 子类，必须单独排除。"""
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def cmp(a, b, path, out):
    """递归比较，差异写进 out: [(path, a, b, kind)]。"""
    def j(k):                      # 拼路径：根路径为空时不加前导点
        return f"{path}.{k}" if path else k

    if a is None and b is None:
        return
    if a is None or b is None:
        out.append((path, a, b, "null-mismatch"))
        return
    if isinstance(a, bool) != isinstance(b, bool):
        out.append((path, a, b, "bool-vs-nonbool"))
        return
    if isinstance(a, bool):
        if a != b:
            out.append((path, a, b, "value"))
        return
    if is_num(a) and is_num(b):
        if math.isnan(a) or math.isnan(b):
            out.append((path, a, b, "nan"))
        elif abs(a - b) > FLOAT_TOL:
            out.append((path, a, b, "value"))
        return
    if isinstance(a, str) and isinstance(b, str):
        if a != b:
            out.append((path, a, b, "value"))
        return
    if isinstance(a, list) and isinstance(b, list):
        if len(a) != len(b):
            out.append((path, a, b, "length"))
            return
        for i, (x, y) in enumerate(zip(a, b)):
            cmp(x, y, f"{path}[{i}]", out)
        return
    if isinstance(a, dict) and isinstance(b, dict):
        ka, kb = set(a), set(b)
        for k in sorted(ka - kb):
            out.append((j(k), a[k], "<缺失>", "key-only-in-A"))
        for k in sorted(kb - ka):
            out.append((j(k), "<缺失>", b[k], "key-only-in-B"))
        for k in sorted(ka & kb):
            cmp(a[k], b[k], j(k), out)
        return
    out.append((path, a, b, "type"))


def flatten(obj, prefix=""):
    """把嵌套 dict 展平成点号路径；list 整体当一个值（顺序敏感）。"""
    out = {}
    if isinstance(obj, dict):
        for k, v in obj.items():
            out.update(flatten(v, f"{prefix}.{k}" if prefix else k))
    else:
        out[prefix] = obj
    return out


def diff_summary(pa, pb, fails):
    sa = flatten((pa.get("summary") or {}).get("A") or {}, "summary.A")
    sb = flatten((pb.get("summary") or {}).get("A") or {}, "summary.A")
    diffs = []
    cmp(sa, sb, "", diffs)
    total = len(set(sa) | set(sb))
    if diffs:
        for path, a, b, kind in diffs:
            fails.append((path, a, b, kind))
    return total, len(diffs)


def diff_records(pa, pb, fails):
    ra = {r.get("id"): r for r in (pa.get("records") or [])}
    rb = {r.get("id"): r for r in (pb.get("records") or [])}
    checks = 0
    if set(ra) != set(rb):
        only_a = sorted(set(ra) - set(rb))
        only_b = sorted(set(rb) - set(ra))
        if only_a:
            fails.append(("records", only_a, "<缺失>", "id-only-in-A"))
        if only_b:
            fails.append(("records", "<缺失>", only_b, "id-only-in-B"))
    for cid in sorted(set(ra) & set(rb)):
        diffs = []
        cmp(ra[cid], rb[cid], cid, diffs)
        checks += len(RECORD_FIELDS)
        for d in diffs:
            # 路径形如 "<id>.<field>" 或 "<id>.<field>[i]" 或 "<id>.field_hits.<key>"
            head = d[0].split(".", 1)[1] if "." in d[0] else ""
            field = head.split("[")[0].split(".")[0]
            if field in RECORD_FIELDS:
                fails.append(d)
    return len(ra), checks


def show(a, b):
    def f(v):
        s = repr(v)
        return s if len(s) <= 60 else s[:57] + "..."
    return f(a), f(b)


def self_test():
    """None vs False 必须被判为不同 —— 这是整份对账能成立的前提。"""
    cases = [
        ({"x": None}, {"x": False}, True,  "null vs false"),
        ({"x": None}, {"x": 0},     True,  "null vs 0"),
        ({"x": True}, {"x": 1},     True,  "true vs 1"),
        ({"x": 1.0},  {"x": 1},     False, "1.0 vs 1（数值互认，不算差异）"),
        ({"x": 1.0},  {"x": 1.0 + 1e-12}, False, "1e-12 差异（容差内）"),
        ({"x": 1.0},  {"x": 1.0 + 1e-6},  True,  "1e-6 差异（超容差）"),
        ({"x": [1, 2]}, {"x": [2, 1]},    True,  "列表顺序不同"),
    ]
    bad = []
    for a, b, should_fail, label in cases:
        out = []
        cmp(a, b, "t", out)
        got_fail = bool(out)
        mark = "ok  " if got_fail == should_fail else "FAIL"
        print(f"  [{mark}] {label:<28} 期望{'有差异' if should_fail else '无差异'}，"
              f"实际{'有差异' if got_fail else '无差异'}")
        if got_fail != should_fail:
            bad.append(label)
    return bad


def main(argv):
    args = [a for a in argv[1:] if not a.startswith("--")]
    no_self = "--no-self-test" in argv
    if len(args) != 2:
        print(__doc__)
        return 2

    if not no_self:
        print("=== 比较规则自检（None/False 必须可区分）===")
        bad = self_test()
        if bad:
            print(f"\n自检失败：{bad}")
            print("比较规则抓不住 None 与 False 的区别，对账结果不可信，拒绝继续。")
            return 1
        print("自检通过。\n")

    pa_path, pb_path = Path(args[0]), Path(args[1])
    try:
        pa = json.loads(pa_path.read_text(encoding="utf-8"))
        pb = json.loads(pb_path.read_text(encoding="utf-8"))
    except Exception as e:                                    # noqa: BLE001
        print(f"读取报告失败：{e}")
        return 2
    for name, p in (("A", pa), ("B", pb)):
        if "summary" not in p or "records" not in p:
            print(f"报告 {name} 缺少 summary/records，不是判分报告：{p_path if name == 'A' else pb_path}")
            return 2

    ga, gb = pa.get("provenance") or {}, pb.get("provenance") or {}
    for k, label in (("golden_sha256", "评测集"), ("cases_run", "实跑题数"), ("repeat", "重复次数")):
        if ga.get(k) != gb.get(k):
            print(f"⚠ 口径不同（{label}）：A={ga.get(k)}  B={gb.get(k)}")
            print("  两份报告本不该比。若坚持要看差异，下面的 FAIL 多半只是口径噪声。\n")

    print(f"对比 {pa_path}  →  {pb_path}")
    print(f"模式 A={ga.get('mode')} B={gb.get('mode')} ｜ "
          f"题数 A={ga.get('cases_run')} B={gb.get('cases_run')}\n")

    fails = []
    n_sum_keys, n_sum_diff = diff_summary(pa, pb, fails)
    n_rec, n_rec_checks = diff_records(pa, pb, fails)

    summary_fails = [f for f in fails if f[0].startswith("summary.A")]
    record_fails = [f for f in fails if not f[0].startswith("summary.A")]

    print(f"--- summary.A：{n_sum_keys} 个键（含嵌套），"
          f"{'全部 PASS' if not summary_fails else f'{n_sum_diff} 处 FAIL'} ---")
    for path, a, b, kind in summary_fails:
        sa, sb = show(a, b)
        print(f"  FAIL {path:<52} 期望(A)={sa:<24} 实际(B)={sb:<24} [{kind}]")
    if not summary_fails:
        print("  PASS")

    print(f"\n--- records：{n_rec} 条 × {len(RECORD_FIELDS)} 个判定字段 = "
          f"{n_rec_checks} 项，"
          f"{'全部 PASS' if not record_fails else f'{len(record_fails)} 处 FAIL'} ---")
    for path, a, b, kind in record_fails:
        sa, sb = show(a, b)
        print(f"  FAIL {path:<52} 期望(A)={sa:<24} 实际(B)={sb:<24} [{kind}]")
    if not record_fails:
        print("  PASS")

    print()
    if fails:
        kinds = {}
        for _p, _a, _b, k in fails:
            kinds[k] = kinds.get(k, 0) + 1
        hint = ""
        if kinds.get("null-mismatch") or kinds.get("bool-vs-nonbool"):
            hint = ("\n最可能的原因：Java 侧把 Optional 字段写成了原始类型（boolean/double/int），"
                    "null 变成 false/0。先查这一点，再查阶段顺序，最后才查公式。")
        print(f"结论：{len(fails)} 处不一致（{kinds}）。{hint}")
        return 1
    print(f"结论：全部一致（summary.A {n_sum_keys} 键 + records {n_rec_checks} 项）。")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
