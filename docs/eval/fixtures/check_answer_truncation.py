#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""答案截断影响的**证据存档**（不是验收闸门）。

闸门在哪：V23 的 DB 约束 `CHECK (answer_full IS NULL OR answer_chars IS NULL
          OR char_length(answer_full) = answer_chars)`。全文没落全就插不进去。
          本脚本不参与放行判定，跑它不会拦住任何东西。

本脚本的用途：三个月后若有人提「反正 8KB 够用了吧」，这里是唯一的反驳材料。
它证明两件事：

  1. 截断会让答案层指标出错；
  2. 但**错的方向不一致** —— 所以"看答案层指标有没有变差"这条判据抓不住截断。

做法：把 edge-cases.json 里 D03 的 answer 截到 8192 字符（模拟 preview 截断），
其余一切不动，重跑同一套判分，对比答案层指标。

实测：
  field_accuracy               1.0 → 0.0      （字段值在 8192 之后，没读到）
  citation_precision           0.5 → 0.667    （← 变好看了）
  cases_with_invalid_citation    2 → 1        （← 少报了一条编造引用）

两个指标往好的方向走。⇒ 不能靠指标变差发现截断 ⇒ 只能靠结构性约束（DB CHECK）
与 answer_full 是否非空来保证。**只在代码注释里承诺"存全文"，等于没存。**

用法：python docs/eval/fixtures/check_answer_truncation.py
退出码 0 = 截断确实有害（"必须存全文"这个结论仍成立）；非 0 = 前提变了，需重新评估。
"""
import copy
import importlib.util
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
LIMIT = 8192


def load_run_eval():
    spec = importlib.util.spec_from_file_location("run_eval", HERE.parent / "run_eval.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def judge_all(re_mod, items, by_id):
    out = []
    for it in items:
        runs = [re_mod._norm_attempt(r, it["id"]) for r in it["runs"]]
        ok = [r for r in runs if not r["error"]]
        out.append(re_mod.judge_case(by_id[it["id"]], ok[-1] if ok else runs[-1], runs))
    return out


def main():
    re_mod = load_run_eval()
    golden = json.loads((HERE.parent / "golden-set-v3.json").read_text(encoding="utf-8"))
    by_id = {c["id"]: c for c in golden["cases"]}
    fixture = json.loads((HERE / "edge-cases.json").read_text(encoding="utf-8"))

    full_items = fixture["cases"]
    trunc_items = copy.deepcopy(full_items)
    for it in trunc_items:
        for r in it["runs"]:
            a = r.get("answer") or ""
            r["answer"] = a[:LIMIT]

    a_full = re_mod.finalize_summary(judge_all(re_mod, full_items, by_id))[0]["A"]
    a_trunc = re_mod.finalize_summary(judge_all(re_mod, trunc_items, by_id))[0]["A"]

    keys = ("field_accuracy", "citation_precision", "cases_with_invalid_citation",
            "n_field_cases")
    print(f"{'答案层指标':<30}{'全文':>10}{'8KB 截断':>12}{'变化':>10}")
    worse = better = 0
    for k in keys:
        vf, vt = a_full["answer"].get(k), a_trunc["answer"].get(k)
        delta = round(vt - vf, 3) if isinstance(vf, (int, float)) and isinstance(vt, (int, float)) else None
        print(f"{k:<30}{str(vf):>10}{str(vt):>12}{str(delta):>10}")
        if k == "citation_precision" and delta is not None and delta > 0:
            better += 1
        if k in ("field_accuracy", "cases_with_invalid_citation") and delta is not None and delta < 0:
            worse += 1

    d03 = full_items[7]
    ans = d03["runs"][0]["answer"]
    tail = ans[LIMIT:]
    print(f"\nD03.answer_chars  全文={len(ans)}  截断={len(ans[:LIMIT])}")
    print(f"D03 第 {LIMIT} 字符之后的决定性内容："
          f"'80万元' 出现 {tail.count('80万元')} 次，'第9条' 出现 {tail.count('第9条')} 次")

    print()
    if better == 1 and worse == 2:
        print("结论：截断使 citation_precision 变大、field_accuracy 变小、invalid_citation 少报。")
        print("     方向不一致 ⇒ 不能靠『指标变差』发现截断 ⇒ 服务端判分必须读全文。")
        return 0
    print("结论：截断的影响模式与预期不符，『必须读全文』这个前提需要重新评估。")
    return 1


if __name__ == "__main__":
    sys.exit(main())
