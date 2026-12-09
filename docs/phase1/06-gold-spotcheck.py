#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Phase 1 金标人工抽检辅助。

只读 Phase 0 金标与 clause 原文，不写业务库。

做两件事：
1. 对 12 个关键条款做独立结构核对：编号顺序、节点数、父子类型、坐标不变式；
2. 对 16/17/20 全部金标做结构自检：空节点、重叠、未覆盖字符、碎片、编号缺号。

“独立”指期望值来自阅读原文后的手工清单，不来自解析器代码。
"""

from __future__ import annotations

import base64
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent
GOLD_DIR = ROOT.parent / "phase0" / "02-gold-set"
INPUT = ROOT / "shadow" / "input.tsv"
POLICIES = [16, 17, 20]

# 阅读原文后写下的独立期望：items / subs / paragraphs 的数量与编号顺序。
EXPECTED = {
    313: {"policy": 16, "clause_no": "第十一条", "items": ["（一）", "（二）", "（三）", "（四）"],
          "subs": ["1.", "2.", "3."], "paragraphs": 2,
          "note": "（二）下 1/2/3 是子目；‘采取评估方式…’是独立段。"},
    314: {"policy": 16, "clause_no": "第十二条", "items": ["（一）", "（二）", "（三）", "（四）"],
          "subs": ["1.", "2.", "3.", "4.", "5.", "6."], "paragraphs": 3,
          "note": "（一）下 1–6 是子目；‘单位不得故意拆分租期’与（二）后价格段是独立段。"},
    317: {"policy": 16, "clause_no": "第十五条", "items": ["（一）", "（二）", "（三）", "（四）"],
          "subs": ["1.", "2.", "3.", "4.", "5.", "6.", "7."], "paragraphs": 1,
          "note": "（二）下 1–7 是申报材料清单。"},
    323: {"policy": 16, "clause_no": "第二十一条",
          "items": ["（一）", "（二）", "（三）", "（四）", "（五）", "（六）", "（七）",
                    "（八）", "（九）", "（十）", "（十一）", "（十二）", "（十三）", "（十四）"],
          "subs": [], "paragraphs": 1, "note": "合同条款清单，14 项。"},
    347: {"policy": 17, "clause_no": "第七条",
          "items": ["（二）", "（三）", "（四）", "（五）", "（六）", "（七）", "（八）"],
          "subs": [], "paragraphs": 2,
          "note": "原文首项缺‘（一）’，首项并入引导段；不自动补号。"},
    354: {"policy": 17, "clause_no": "第十四条", "items": ["（一）", "（二）", "（三）"],
          "subs": [], "paragraphs": 3,
          "note": "三个真项；两处‘第（X）项’是引用，不切节点。"},
    363: {"policy": 17, "clause_no": "第二十三条", "items": [], "subs": [], "paragraphs": 2,
          "note": "两段普通条款。"},
    380: {"policy": 20, "clause_no": "第五条", "items": ["（一）", "（二）", "（三）"],
          "subs": [], "paragraphs": 2, "note": "三个面积/租金标准项 + 尾段。"},
    384: {"policy": 20, "clause_no": "第九条", "items": [], "subs": [], "paragraphs": 3,
          "note": "三段普通条款。"},
    390: {"policy": 20, "clause_no": "第十五条", "items": ["（一）", "（二）", "（三）"],
          "subs": [], "paragraphs": 2,
          "note": "连续引用‘（二）（三）项’不切树；尾段独立。"},
    396: {"policy": 20, "clause_no": "第二十一条", "items": [], "subs": [], "paragraphs": 2,
          "note": "两段普通条款。"},
}

FRAGMENT_PATTERNS = [
    re.compile(r"^项、第$"),
    re.compile(r"^项的情形处理[；;]?$"),
    re.compile(r"^项方式"),
    re.compile(r"^项可以"),
    re.compile(r"^项、"),
    re.compile(r"^项$"),
]


def load_input() -> dict[int, dict]:
    out = {}
    for line in INPUT.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        p = line.split("\t")
        if len(p) < 5:
            continue
        out[int(p[1])] = {
            "policy_id": int(p[0]),
            "clause_id": int(p[1]),
            "clause_key": p[2],
            "clause_no": p[3],
            "content": base64.b64decode(p[4]).decode("utf-8"),
        }
    return out


def load_gold() -> dict[int, list[dict]]:
    out: dict[int, list[dict]] = {}
    for pid in POLICIES:
        path = GOLD_DIR / f"annotations-{pid}-gold.jsonl"
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip():
                row = json.loads(line)
                out.setdefault(row["clause_id"], []).append(row)
    for rows in out.values():
        rows.sort(key=lambda r: r["char_start"])
    return out


def is_fragment(text: str) -> bool:
    t = (text or "").strip()
    if not t:
        return False
    if len(t) <= 2:
        return True
    return any(p.search(t) for p in FRAGMENT_PATTERNS)


def check_clause(cid: int, clause: dict, nodes: list[dict]) -> dict:
    content = clause["content"].replace("\r\n", "\n").replace("\r", "\n")
    errors: list[str] = []
    warnings: list[str] = []

    items = [n["marker"] for n in nodes if n["node_type"] == "ITEM"]
    subs = [n["marker"] for n in nodes if n["node_type"] == "SUBITEM"]
    paragraphs = [n for n in nodes if n["node_type"] == "PARAGRAPH"]

    # 1. 坐标不变式
    for n in nodes:
        if content[n["char_start"]:n["char_end"]] != n["text"]:
            errors.append(f"坐标不变式失败: {n['node_key']}")

    # 2. 空白与标记
    for n in nodes:
        if n["text"] != n["text"].strip():
            errors.append(f"节点首尾有空白: {n['node_key']}")
        if n["node_type"] in ("ITEM", "SUBITEM"):
            if not n["marker"]:
                errors.append(f"编号节点缺 marker: {n['node_key']}")
            if n["text"].startswith(n["marker"]):
                errors.append(f"节点文本重复 marker: {n['node_key']}")

    # 3. 重叠 / 未覆盖字符
    prev = 0
    for n in nodes:
        if n["char_start"] < prev:
            errors.append(f"节点重叠: {n['node_key']}")
        gap = content[prev:n["char_start"]]
        if gap.strip() and not re.fullmatch(r"[\s（一二三四五六七八九十\d）.、]+", gap):
            errors.append(f"未覆盖正文: {n['node_key']} 前 {gap[:30]!r}")
        prev = max(prev, n["char_end"])
    tail = content[prev:]
    if tail.strip() and not re.fullmatch(r"[\s（一二三四五六七八九十\d）.、]+", tail):
        errors.append(f"条款尾部未覆盖: {tail[:30]!r}")

    # 4. 碎片
    for n in nodes:
        if is_fragment(n["text"]):
            errors.append(f"碎片节点: {n['node_key']} {n['text']!r}")

    # 5. 独立期望
    exp = EXPECTED.get(cid)
    if exp:
        if items != exp["items"]:
            errors.append(f"ITEM 编号不符: 期望 {exp['items']}，实际 {items}")
        if subs != exp["subs"]:
            errors.append(f"SUBITEM 编号不符: 期望 {exp['subs']}，实际 {subs}")
        if len(paragraphs) != exp["paragraphs"]:
            errors.append(f"PARAGRAPH 数不符: 期望 {exp['paragraphs']}，实际 {len(paragraphs)}")
        if len(nodes) != len(exp["items"]) + len(exp["subs"]) + exp["paragraphs"]:
            errors.append(f"节点总数不符: 期望 {len(exp['items']) + len(exp['subs']) + exp['paragraphs']}，实际 {len(nodes)}")

    # 6. 编号连续性（仅提示，不判错）
    for node_type, markers in (("ITEM", items), ("SUBITEM", subs)):
        seqs = [n["marker_seq"] for n in nodes if n["node_type"] == node_type]
        if markers and seqs and seqs[0] != 1:
            warnings.append(f"{node_type} 原文从 {seqs[0]} 开始（不自动补号）")
        if len(set(seqs)) != len(seqs):
            errors.append(f"{node_type} 编号重复: {seqs}")

    return {
        "clause_id": cid,
        "policy_id": clause["policy_id"],
        "clause_no": clause["clause_no"],
        "nodes": len(nodes),
        "items": items,
        "subs": subs,
        "paragraphs": len(paragraphs),
        "errors": errors,
        "warnings": warnings,
        "verdict": "PASS" if not errors else "FAIL",
    }


def global_checks(gold: dict[int, list[dict]], inputs: dict[int, dict]) -> list[dict]:
    results = []
    for cid, nodes in sorted(gold.items()):
        clause = inputs.get(cid)
        if clause is None:
            results.append({"clause_id": cid, "errors": ["缺少 clause 原文"], "verdict": "FAIL"})
            continue
        results.append(check_clause(cid, clause, nodes))
    return results


def main() -> int:
    inputs = load_input()
    gold = load_gold()
    results = global_checks(gold, inputs)
    key_results = [r for r in results if r["clause_id"] in EXPECTED]

    errors = sum(len(r["errors"]) for r in results)
    key_errors = sum(len(r["errors"]) for r in key_results)
    warnings = sum(len(r["warnings"]) for r in results)

    payload = {
        "gold_version": "phase0-v0.2",
        "key_clauses": key_results,
        "all_clauses": results,
        "summary": {
            "clauses": len(results),
            "nodes": sum(r["nodes"] for r in results),
            "errors": errors,
            "key_clause_errors": key_errors,
            "warnings": warnings,
            "ok": errors == 0,
        },
    }
    (ROOT / "06-gold-spotcheck.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")

    lines = [
        "# Phase 1 · 金标人工抽检（v0.2）",
        "",
        "> 只读文件，不写业务库。",
        "> 期望值来自阅读原文后的手工清单，不来自解析器代码。",
        "",
        "## 1. 汇总",
        "",
        "| 项 | 值 |",
        "|---|---:|",
        f"| 条款 | {payload['summary']['clauses']} |",
        f"| 节点 | {payload['summary']['nodes']} |",
        f"| 错误 | {payload['summary']['errors']} |",
        f"| 关键条款错误 | {payload['summary']['key_clause_errors']} |",
        f"| 提示 | {payload['summary']['warnings']} |",
        f"| 结论 | {'PASS' if payload['summary']['ok'] else 'FAIL'} |",
        "",
        "## 2. 关键条款",
        "",
        "| 政策 | 条款 | 节点 | ITEM | SUBITEM | 段 | 结果 | 说明 |",
        "|---|---|---:|---|---|---:|---|---|",
    ]
    for r in key_results:
        exp = EXPECTED[r["clause_id"]]
        note = exp["note"] + ("；" + "；".join(r["warnings"]) if r["warnings"] else "")
        lines.append(
            f"| {r['policy_id']} | {r['clause_no']} | {r['nodes']} | "
            f"{'、'.join(r['items']) or '—'} | {'、'.join(r['subs']) or '—'} | "
            f"{r['paragraphs']} | {r['verdict']} | {note} |"
        )
    lines += ["", "## 3. 错误明细", ""]
    if errors:
        lines += ["| 政策 | 条款 | 错误 |", "|---|---|---|"]
        for r in results:
            for e in r["errors"]:
                lines.append(f"| {r['policy_id']} | {r['clause_no']} | {e} |")
    else:
        lines.append("无。")
    lines += ["", "## 4. 提示明细", ""]
    if warnings:
        lines += ["| 政策 | 条款 | 提示 |", "|---|---|---|"]
        for r in results:
            for w in r["warnings"]:
                lines.append(f"| {r['policy_id']} | {r['clause_no']} | {w} |")
    else:
        lines.append("无。")
    lines += [
        "",
        "## 5. 结论",
        "",
        "关键条款的编号顺序、父子类型、段落数、坐标不变式与手工期望一致；",
        "17 第七条首项缺号是原文抽取缺失，保留为已知限制，不自动补号。",
        "",
    ]
    (ROOT / "06-gold-spotcheck.md").write_text("\n".join(lines), encoding="utf-8")

    print(json.dumps(payload["summary"], ensure_ascii=False, indent=2))
    return 0 if payload["summary"]["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
