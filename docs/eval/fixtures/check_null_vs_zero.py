#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""证明「零覆盖时给 null 而不是 0」这条约定**真的被钉住了**（负向变异，不改仓库）。

    python docs/eval/fixtures/check_null_vs_zero.py        # 期望 exit 0

为什么需要这个脚本：
    `empty-coverage-cases.json` 里的两题既不配禁源、也不配 expect_fields、答案里也没有条号，
    于是 `forbidden_source_hits` / `cross_domain_leaks` / `field_accuracy` / `citation_precision`
    全都取 null。这在报表上读作「没测」，而不是「测了、零缺陷」。
    但如果只在 expected 里写 null、没人验过「写成 0 会怎样」，那这条约定就只是纸面约定。

做法（与 check_answer_truncation.py 同一套路：预期值手算，变异实测）：
    1. 基线：从 fixture 判出 summary，确认那 5 个键是 None、`zero_coverage_metrics` 一条不少。
    2. 变异 A：把 None 改成 0（模拟「Java 无配置时返回 0」）。
       ⇒ `zero_coverage_metrics` 里对应的条目必须消失（因为它的判据就是「值为 None」）。
    3. 变异 B：用 `diff_reports.cmp()` 把变异后的块与 expected 比一次。
       ⇒ 必须报出 `null-mismatch`。**这一条才是真正的拦截点**：expected 里写了 null，
         对账就会红；`zero_coverage_metrics` 只是给人看的点名册。
    4. 两处都不动 = 失败。只在文档里写「null 不是 0」= 等于没写。

这不是闸门，是**证据留档**：它证明的是「如果有人把 null 改成 0，我们看得见」，
不是「实现的 null 一定对」。
"""
import importlib.util
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
EVAL_DIR = HERE.parent

FIXTURE = HERE / "empty-coverage-cases.json"
EXPECTED = HERE / "expected" / "empty-coverage-cases.expected.json"
GOLDEN = EVAL_DIR / "golden-set-v3.json"

# 这两组键在「一题都没配」时必须为 null：前面的取数分组为空，不是算出来 0
NULL_KEYS = ("cross_domain_leaks", "forbidden_source_hits")
ANSWER_NULL_KEYS = ("refusal_accuracy", "citation_precision", "field_accuracy")


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def build(re, records, mutate):
    """判出 summary.A；mutate=True 时把『没得测』的 null 改成 0，并**重算点名册**。

    重算这一步是关键：点名册的判据就是「值为 None」。改完值却不重算，
    等于拿着一张旧名单去证明新结论，变异实验会假通过。
    """
    block = re.finalize_summary(records)[0]["A"]
    if not mutate:
        return block
    block = json.loads(json.dumps(block))       # 深拷贝，别污染基线
    for k in NULL_KEYS:
        if block.get(k) is None:
            block[k] = 0
    ans = block.get("answer") or {}
    for k in ANSWER_NULL_KEYS:
        if ans.get(k) is None:
            ans[k] = 0
    block["zero_coverage_metrics"] = re.zero_coverage_metrics(block)
    return block


def main():
    re = load("run_eval", EVAL_DIR / "run_eval.py")
    dr = load("diff_reports", HERE / "diff_reports.py")
    ge = load("gen_expected", HERE / "gen_expected.py")
    prune = ge.prune_latency          # expected 里的 latency 块只留 n，比较前必须同步裁

    raw = json.loads(FIXTURE.read_text(encoding="utf-8"))
    by_id = {c["id"]: c for c in json.loads(GOLDEN.read_text(encoding="utf-8"))["cases"]}
    records = []
    for item in raw["cases"]:
        runs = [re._norm_attempt(r, item["id"]) for r in item["runs"]]
        ok = [r for r in runs if not r["error"]]
        records.append(re.judge_case(by_id[item["id"]], ok[-1] if ok else runs[-1], runs))

    base = build(re, records, mutate=False)
    mut = build(re, records, mutate=True)
    exp = json.loads(EXPECTED.read_text(encoding="utf-8"))["summary_a"]
    problems = []

    # ---- 1) 基线：这 5 个键必须真的是 null ----
    print("=== 1) 基线：零覆盖的键必须是 null（不是 0、也不是缺键）===")
    for k in NULL_KEYS:
        v = base.get(k, "<缺键>")
        ok = v is None
        print(f"  [{'ok  ' if ok else 'FAIL'}] {k:<24} = {v!r}")
        if not ok:
            problems.append(f"基线 {k} 不是 null，实际 {v!r}")
    for k in ANSWER_NULL_KEYS:
        v = (base.get("answer") or {}).get(k, "<缺键>")
        ok = v is None
        print(f"  [{'ok  ' if ok else 'FAIL'}] answer.{k:<17} = {v!r}")
        if not ok:
            problems.append(f"基线 answer.{k} 不是 null，实际 {v!r}")

    # ---- 2) 基线：zero_coverage_metrics 必须把它们一个不漏地点名 ----
    print("\n=== 2) 基线：zero_coverage_metrics 一个不漏 ===")
    named = base.get("zero_coverage_metrics") or []
    must = (list(NULL_KEYS)
            + ["forbid_coverage=0/2", "forbid_source_coverage=0/2"]
            + [f"answer.{k}" for k in ANSWER_NULL_KEYS]
            + ["zero_source_on_refuse"])
    for k in must:
        ok = k in named
        print(f"  [{'ok  ' if ok else 'FAIL'}] 点名 {k}")
        if not ok:
            problems.append(f"zero_coverage_metrics 漏了 {k}")
    extra = [k for k in named if k not in must]
    print(f"  （实测点名 {len(named)} 项；其中非预期的：{extra or '无'}）")

    # ---- 3) 变异 A：null → 0，点名册必须缩水 ----
    print("\n=== 3) 变异 A：把 null 改成 0 ⇒ zero_coverage_metrics 必须缩水 ===")
    named_mut = mut.get("zero_coverage_metrics") or []
    gone = [k for k in named if k not in named_mut]
    ok = bool(gone)
    print(f"  [{'ok  ' if ok else 'FAIL'}] 点名数 {len(named)} → {len(named_mut)}，掉了 {len(gone)} 项：{gone}")
    if not ok:
        problems.append("把 null 改成 0 之后 zero_coverage_metrics 没有任何变化 —— 点名册是死的")

    # ---- 4) 变异 B：对账必须报 null-mismatch（真正的拦截点）----
    print("\n=== 4) 变异 B：与 expected 对账必须报 null-mismatch ===")
    fails = []
    dr.cmp(dr.flatten(exp), dr.flatten(prune(mut)), "", fails)
    null_fails = [f for f in fails if len(f) > 3 and f[3] == "null-mismatch"]
    print(f"  变异后对账失败 {len(fails)} 处，其中 null-mismatch {len(null_fails)} 处：")
    for f in null_fails:
        print(f"    - {f[0]}: expected={f[1]!r} java={f[2]!r}")
    if not null_fails:
        problems.append("null 改成 0 之后对账没报 null-mismatch —— expected 里的 null 拦不住")

    # ---- 5) 反证：未变异时必须全 PASS ----
    print("\n=== 5) 反证：未变异时对账必须 0 处失败 ===")
    base_fails = []
    dr.cmp(dr.flatten(exp), dr.flatten(prune(base)), "", base_fails)
    print(f"  [{'ok  ' if not base_fails else 'FAIL'}] 未变异对账失败 {len(base_fails)} 处")
    if base_fails:
        for f in base_fails:
            print(f"    - {f[0]}: {f[1]!r} vs {f[2]!r} ({f[3]})")
        problems.append("未变异时基线就对不上 expected")

    print()
    if problems:
        print("结论：约定没有被钉住 ——")
        for p in problems:
            print("  -", p)
        return 1
    print("结论：null 与 0 的区分被两处同时钉住。")
    print("      ① zero_coverage_metrics 会点名（给人看）；")
    print("      ② diff_reports 会报 null-mismatch（给 CI 看）。")
    print("      把 null 写成 0 时这两处都会响 —— 不是靠某个人记得。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
