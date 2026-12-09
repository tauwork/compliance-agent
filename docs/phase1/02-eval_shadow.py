#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Phase 1 shadow 对比：shadow JSONL vs Phase 0 结构金标。

只读文件，不写业务库。
"""

from __future__ import annotations

import json
import re
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent
GOLD_DIR = ROOT.parent / "phase0" / "02-gold-set"
SHADOW_DIR = ROOT / "shadow"
POLICIES = [16, 17, 20]
FRAGMENT_PATTERNS = [
    re.compile(r"^项、第$"),
    re.compile(r"^项的情形处理[；;]?$"),
    re.compile(r"^项方式"),
    re.compile(r"^项可以"),
    re.compile(r"^项、"),
    re.compile(r"^项$"),
]


def load_jsonl(path: Path):
    return [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines() if x.strip()]


def norm_no_ws(s: str) -> str:
    return re.sub(r"\s+", "", s or "")


def is_fragment(text: str) -> bool:
    t = (text or "").strip()
    if not t:
        return False
    if len(t) <= 2:
        return True
    return any(p.search(t) for p in FRAGMENT_PATTERNS)


def marker_match(a: str, b: str) -> bool:
    if not b:
        return True
    x, y = norm_no_ws(a), norm_no_ws(b)
    if not x or not y:
        return False
    if x == y or y in x or x in y:
        return True
    if y.endswith("."):
        return y[:-1] in x
    return False


def greedy_overlap(gold: list[dict], shadow: list[dict]):
    pairs = []
    for gi, g in enumerate(gold):
        gs, ge = g["char_start"], g["char_end"]
        for si, s in enumerate(shadow):
            ss, se = s["char_start"], s["char_end"]
            ov = max(0, min(ge, se) - max(gs, ss))
            if ov > 0:
                pairs.append((ov, gi, si))
    pairs.sort(reverse=True)
    used_g, used_s = set(), set()
    matched = []
    ov_sum = 0
    for ov, gi, si in pairs:
        if gi in used_g or si in used_s:
            continue
        used_g.add(gi)
        used_s.add(si)
        matched.append((gi, si, ov))
        ov_sum += ov
    return matched, ov_sum


def edge_key(e: dict):
    return (e.get("edge_type"), e.get("from_char_start"), e.get("from_char_end"))


def identity_key(n: dict):
    """结构身份：范围 + 类型 + 编号 + 父级 + node_key。"""
    return (
        n.get("char_start"),
        n.get("char_end"),
        n.get("node_type"),
        n.get("marker") or "",
        n.get("marker_seq"),
        n.get("parent_key"),
        n.get("node_key"),
    )


def evaluate(pid: int):
    gold = load_jsonl(GOLD_DIR / f"annotations-{pid}-gold.jsonl")
    shadow = load_jsonl(SHADOW_DIR / f"annotations-{pid}-shadow.jsonl")
    gold_by_clause: dict[int, list[dict]] = {}
    shadow_by_clause: dict[int, list[dict]] = {}
    for g in gold:
        gold_by_clause.setdefault(g["clause_id"], []).append(g)
    for s in shadow:
        shadow_by_clause.setdefault(s["clause_id"], []).append(s)

    totals = {
        "clauses": 0,
        "gold_nodes": 0,
        "shadow_nodes": 0,
        "empty_nodes": 0,
        "fragment_nodes": 0,
        "exact_matches": 0,
        "identity_matches": 0,
        "matched_pairs": 0,
        "type_mismatches": 0,
        "marker_seq_mismatches": 0,
        "parent_mismatches": 0,
        "node_key_mismatches": 0,
        "overlap_sum": 0,
        "gold_chars": 0,
        "shadow_chars": 0,
        "marker_checked": 0,
        "marker_mismatches": 0,
        "gold_edges": 0,
        "shadow_edges": 0,
        "matched_edges": 0,
        "shadow_resolved_edges": 0,
        "item_refs": 0,
        "item_refs_resolved": 0,
        "article_refs": 0,
        "article_refs_resolved": 0,
    }
    fragments = []
    marker_examples = []

    for cid, gs in gold_by_clause.items():
        ss = shadow_by_clause.get(cid, [])
        totals["clauses"] += 1
        totals["gold_nodes"] += len(gs)
        totals["shadow_nodes"] += len(ss)
        totals["gold_chars"] += sum(max(0, g["char_end"] - g["char_start"]) for g in gs)
        totals["shadow_chars"] += sum(max(0, s["char_end"] - s["char_start"]) for s in ss)
        for s in ss:
            if not (s.get("text") or "").strip():
                totals["empty_nodes"] += 1
            if is_fragment(s.get("text") or ""):
                totals["fragment_nodes"] += 1
                if len(fragments) < 20:
                    fragments.append({
                        "policy_id": pid,
                        "clause_id": cid,
                        "clause_no": s.get("clause_no"),
                        "node_type": s.get("node_type"),
                        "marker": s.get("marker"),
                        "text": s.get("text"),
                    })

        gold_spans = {(g["char_start"], g["char_end"]) for g in gs}
        shadow_spans = {(s["char_start"], s["char_end"]) for s in ss}
        totals["exact_matches"] += len(gold_spans & shadow_spans)

        gold_ids = {identity_key(g) for g in gs}
        shadow_ids = {identity_key(s) for s in ss}
        totals["identity_matches"] += len(gold_ids & shadow_ids)

        matched, ov_sum = greedy_overlap(gs, ss)
        totals["overlap_sum"] += ov_sum
        for gi, si, _ in matched:
            g, s = gs[gi], ss[si]
            totals["matched_pairs"] += 1
            if (g.get("node_type") or "") != (s.get("node_type") or ""):
                totals["type_mismatches"] += 1
            if g.get("marker_seq") != s.get("marker_seq"):
                totals["marker_seq_mismatches"] += 1
            if (g.get("parent_key") or "") != (s.get("parent_key") or ""):
                totals["parent_mismatches"] += 1
            if (g.get("node_key") or "") != (s.get("node_key") or ""):
                totals["node_key_mismatches"] += 1
            if g.get("marker"):
                totals["marker_checked"] += 1
                if not marker_match(s.get("marker") or "", g.get("marker") or ""):
                    totals["marker_mismatches"] += 1
                    if len(marker_examples) < 20:
                        marker_examples.append({
                            "policy_id": pid,
                            "clause_id": cid,
                            "clause_no": s.get("clause_no"),
                            "gold_marker": g.get("marker"),
                            "shadow_marker": s.get("marker"),
                            "gold_text": (g.get("text") or "")[:60],
                            "shadow_text": (s.get("text") or "")[:60],
                        })

        # edge matching: same type + same from_char span
        gold_edges = [e for g in gs for e in (g.get("edges") or [])]
        shadow_edges = [e for s in ss for e in (s.get("edges") or [])]
        totals["gold_edges"] += len(gold_edges)
        totals["shadow_edges"] += len(shadow_edges)
        totals["shadow_resolved_edges"] += sum(
            1 for e in shadow_edges if e.get("status") == "RESOLVED"
        )
        for e in shadow_edges:
            if e.get("edge_type") != "REFERENCE":
                continue
            target = e.get("target_text") or ""
            if target.startswith("（") and target.endswith("）"):
                totals["item_refs"] += 1
                if e.get("status") == "RESOLVED":
                    totals["item_refs_resolved"] += 1
            elif "条" in target:
                totals["article_refs"] += 1
                if e.get("status") == "RESOLVED":
                    totals["article_refs_resolved"] += 1
        gset = {edge_key(e) for e in gold_edges}
        sset = {edge_key(e) for e in shadow_edges}
        totals["matched_edges"] += len(gset & sset)

    def ratio(n, d):
        return round(n / d, 4) if d else 0.0

    exact_p = ratio(totals["exact_matches"], totals["shadow_nodes"])
    exact_r = ratio(totals["exact_matches"], totals["gold_nodes"])
    exact_f1 = round(2 * exact_p * exact_r / (exact_p + exact_r), 4) if (exact_p + exact_r) else 0.0
    overlap_p = ratio(totals["overlap_sum"], totals["shadow_chars"])
    overlap_r = ratio(totals["overlap_sum"], totals["gold_chars"])
    overlap_f1 = round(2 * overlap_p * overlap_r / (overlap_p + overlap_r), 4) if (overlap_p + overlap_r) else 0.0
    edge_p = ratio(totals["matched_edges"], totals["shadow_edges"])
    edge_r = ratio(totals["matched_edges"], totals["gold_edges"])
    edge_f1 = round(2 * edge_p * edge_r / (edge_p + edge_r), 4) if (edge_p + edge_r) else 0.0
    resolution_rate = ratio(totals["shadow_resolved_edges"], totals["shadow_edges"])

    totals.update({
        "exact_precision": exact_p,
        "exact_recall": exact_r,
        "exact_f1": exact_f1,
        "overlap_precision": overlap_p,
        "overlap_recall": overlap_r,
        "overlap_f1": overlap_f1,
        "fragment_rate": ratio(totals["fragment_nodes"], totals["shadow_nodes"]),
        "marker_mismatch_rate": ratio(totals["marker_mismatches"], totals["marker_checked"]),
        "edge_precision": edge_p,
        "edge_recall": edge_r,
        "edge_f1": edge_f1,
        "reference_resolution_rate": resolution_rate,
        "item_reference_resolution_rate": ratio(totals["item_refs_resolved"], totals["item_refs"]),
        "article_reference_resolution_rate": ratio(totals["article_refs_resolved"], totals["article_refs"]),
        "identity_precision": ratio(totals["identity_matches"], totals["shadow_nodes"]),
        "identity_recall": ratio(totals["identity_matches"], totals["gold_nodes"]),
        "identity_f1": round(2 * ratio(totals["identity_matches"], totals["shadow_nodes"])
                             * ratio(totals["identity_matches"], totals["gold_nodes"])
                             / (ratio(totals["identity_matches"], totals["shadow_nodes"])
                                + ratio(totals["identity_matches"], totals["gold_nodes"])), 4)
        if totals["identity_matches"] else 0.0,
        "type_mismatch_rate": ratio(totals["type_mismatches"], totals["matched_pairs"]),
        "marker_seq_mismatch_rate": ratio(totals["marker_seq_mismatches"], totals["matched_pairs"]),
        "parent_mismatch_rate": ratio(totals["parent_mismatches"], totals["matched_pairs"]),
        "node_key_mismatch_rate": ratio(totals["node_key_mismatches"], totals["matched_pairs"]),
    })
    return totals, fragments, marker_examples


def main():
    result = {
        "phase": "phase1-shadow",
        "gold_version": "phase0-v0.2",
        "generated_at": datetime.now().isoformat(timespec="seconds"),
        "policies": {},
        "fragments": [],
        "marker_examples": [],
    }
    overall = None
    for pid in POLICIES:
        m, frags, markers = evaluate(pid)
        result["policies"][str(pid)] = m
        result["fragments"].extend(frags)
        result["marker_examples"].extend(markers)
        if overall is None:
            overall = {k: 0 for k, v in m.items() if isinstance(v, int)}
        for k in overall:
            overall[k] += m[k]

    def ratio(n, d):
        return round(n / d, 4) if d else 0.0

    exact_p = ratio(overall["exact_matches"], overall["shadow_nodes"])
    exact_r = ratio(overall["exact_matches"], overall["gold_nodes"])
    exact_f1 = round(2 * exact_p * exact_r / (exact_p + exact_r), 4) if (exact_p + exact_r) else 0.0
    overlap_p = ratio(overall["overlap_sum"], overall["shadow_chars"])
    overlap_r = ratio(overall["overlap_sum"], overall["gold_chars"])
    overlap_f1 = round(2 * overlap_p * overlap_r / (overlap_p + overlap_r), 4) if (overlap_p + overlap_r) else 0.0
    edge_p = ratio(overall["matched_edges"], overall["shadow_edges"])
    edge_r = ratio(overall["matched_edges"], overall["gold_edges"])
    edge_f1 = round(2 * edge_p * edge_r / (edge_p + edge_r), 4) if (edge_p + edge_r) else 0.0
    overall.update({
        "exact_precision": exact_p,
        "exact_recall": exact_r,
        "exact_f1": exact_f1,
        "overlap_precision": overlap_p,
        "overlap_recall": overlap_r,
        "overlap_f1": overlap_f1,
        "fragment_rate": ratio(overall["fragment_nodes"], overall["shadow_nodes"]),
        "marker_mismatch_rate": ratio(overall["marker_mismatches"], overall["marker_checked"]),
        "edge_precision": edge_p,
        "edge_recall": edge_r,
        "edge_f1": edge_f1,
        "reference_resolution_rate": ratio(overall["shadow_resolved_edges"], overall["shadow_edges"]),
        "item_reference_resolution_rate": ratio(overall["item_refs_resolved"], overall["item_refs"]),
        "article_reference_resolution_rate": ratio(overall["article_refs_resolved"], overall["article_refs"]),
        "identity_precision": ratio(overall["identity_matches"], overall["shadow_nodes"]),
        "identity_recall": ratio(overall["identity_matches"], overall["gold_nodes"]),
        "identity_f1": round(
            2 * ratio(overall["identity_matches"], overall["shadow_nodes"])
            * ratio(overall["identity_matches"], overall["gold_nodes"])
            / (ratio(overall["identity_matches"], overall["shadow_nodes"])
               + ratio(overall["identity_matches"], overall["gold_nodes"])), 4)
        if overall["identity_matches"] else 0.0,
        "type_mismatch_rate": ratio(overall["type_mismatches"], overall["matched_pairs"]),
        "marker_seq_mismatch_rate": ratio(overall["marker_seq_mismatches"], overall["matched_pairs"]),
        "parent_mismatch_rate": ratio(overall["parent_mismatches"], overall["matched_pairs"]),
        "node_key_mismatch_rate": ratio(overall["node_key_mismatches"], overall["matched_pairs"]),
    })
    result["overall"] = overall

    (ROOT / "03-shadow.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")

    def pct(x):
        return f"{x * 100:.1f}%"

    lines = [
        "# Phase 1 Shadow 对比报告",
        "",
        f"- 生成时间：{result['generated_at']}",
        f"- 金标版本：{result['gold_version']}",
        "- 范围：16 / 17 / 20；18 holdout、19 reference 不计分。",
        "- 对比：Phase 1 shadow JSONL vs Phase 0 结构金标。",
        "",
        "## 1. 总体指标",
        "",
        "| 指标 | 值 |",
        "|---|---:|",
        f"| 金标节点 | {overall['gold_nodes']} |",
        f"| Shadow 节点 | {overall['shadow_nodes']} |",
        f"| 空节点 | {overall['empty_nodes']} |",
        f"| 碎片节点 | {overall['fragment_nodes']} ({pct(overall['fragment_rate'])}) |",
        f"| 精确边界 P / R / F1 | {pct(overall['exact_precision'])} / {pct(overall['exact_recall'])} / {pct(overall['exact_f1'])} |",
        f"| 重叠边界 P / R / F1 | {pct(overall['overlap_precision'])} / {pct(overall['overlap_recall'])} / {pct(overall['overlap_f1'])} |",
        f"| 编号错位率 | {pct(overall['marker_mismatch_rate'])} |",
        f"| 结构身份 P / R / F1（范围+类型+编号+父级+node_key） | {pct(overall['identity_precision'])} / {pct(overall['identity_recall'])} / {pct(overall['identity_f1'])} |",
        f"| 类型错配率 | {pct(overall['type_mismatch_rate'])} |",
        f"| 父级错配率 | {pct(overall['parent_mismatch_rate'])} |",
        f"| node_key 错配率 | {pct(overall['node_key_mismatch_rate'])} |",
        f"| 边 P / R / F1 | {pct(overall['edge_precision'])} / {pct(overall['edge_recall'])} / {pct(overall['edge_f1'])} |",
        f"| 条内项引用解析率 | {pct(overall['item_reference_resolution_rate'])} |",
        f"| 跨条引用解析率 | {pct(overall['article_reference_resolution_rate'])}（Phase 1 不解析跨条） |",
        "",
        "## 2. 分政策",
        "",
        "| 政策 | 金标节点 | Shadow 节点 | 碎片 | 精确 F1 | 结构身份 F1 | 类型错配率 | 父级错配率 | 边 F1 | 条内项引用解析率 |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|",
    ]
    for pid in POLICIES:
        m = result["policies"][str(pid)]
        item_rate = pct(m["item_reference_resolution_rate"]) if m["item_refs"] else "N/A"
        lines.append(
            f"| {pid} | {m['gold_nodes']} | {m['shadow_nodes']} | {m['fragment_nodes']} | "
            f"{pct(m['exact_f1'])} | {pct(m['identity_f1'])} | {pct(m['type_mismatch_rate'])} | "
            f"{pct(m['parent_mismatch_rate'])} | {pct(m['edge_f1'])} | {item_rate} |"
        )
    lines += [
        "",
        "## 3. 碎片样例",
        "",
    ]
    if result["fragments"]:
        lines += ["| 政策 | 条款 | 类型 | 编号 | 文本 |", "|---|---|---|---|---|"]
        for f in result["fragments"][:20]:
            text = (f.get("text") or "").replace("|", "\\|").replace("\n", " ")
            lines.append(f"| {f['policy_id']} | {f['clause_no']} | {f['node_type']} | {f['marker']} | {text} |")
    else:
        lines.append("无。")
    lines += [
        "",
        "## 4. 编号错位样例",
        "",
    ]
    if result["marker_examples"]:
        lines += ["| 政策 | 条款 | 金标编号 | Shadow 编号 | 金标文本 | Shadow 文本 |", "|---|---|---|---|---|---|"]
        for f in result["marker_examples"][:20]:
            gt = (f.get("gold_text") or "").replace("|", "\\|").replace("\n", " ")
            st = (f.get("shadow_text") or "").replace("|", "\\|").replace("\n", " ")
            lines.append(f"| {f['policy_id']} | {f['clause_no']} | {f.get('gold_marker')} | {f.get('shadow_marker')} | {gt} | {st} |")
    else:
        lines.append("无。")
    lines += [
        "",
        "## 5. Phase 1 Gate",
        "",
        "| 门禁 | 目标 | 当前 | 结果 |",
        "|---|---:|---:|---|",
        f"| boundary F1 | ≥ 95% | {pct(overall['exact_f1'])} | {'PASS' if overall['exact_f1'] >= 0.95 else 'FAIL'} |",
        f"| 碎片 | 0 | {overall['fragment_nodes']} | {'PASS' if overall['fragment_nodes'] == 0 else 'FAIL'} |",
        f"| 空节点 | 0 | {overall['empty_nodes']} | {'PASS' if overall['empty_nodes'] == 0 else 'FAIL'} |",
        f"| 编号连续性 | 100% | {pct(1 - overall['marker_mismatch_rate'])} | {'PASS' if overall['marker_mismatch_rate'] == 0 else 'FAIL'} |",
        f"| 结构身份 F1（范围+类型+父级+node_key） | ≥ 95% | {pct(overall['identity_f1'])} | {'PASS' if overall['identity_f1'] >= 0.95 else 'FAIL'} |",
        f"| 类型错配 | 0 | {overall['type_mismatches']} | {'PASS' if overall['type_mismatches'] == 0 else 'FAIL'} |",
        f"| 父级错配 | 0 | {overall['parent_mismatches']} | {'PASS' if overall['parent_mismatches'] == 0 else 'FAIL'} |",
        f"| 条内项引用解析率 | ≥ 95% | {pct(overall['item_reference_resolution_rate'])} | {'PASS' if overall['item_reference_resolution_rate'] >= 0.95 else 'FAIL'} |",
        f"| 跨条引用解析率 | Phase 3 目标 | {pct(overall['article_reference_resolution_rate'])} | N/A |",
        "",
        "> 本报告是 Phase 1 shadow 对照，不切换生产。",
        "> 注意：金标 v0.2 已修正 16 第十一/十二/十五条第 2/4/6 个数字子项被误标为 ITEM 的问题；",
        "> 但金标仍与解析器同源，精确边界 100% 只能说明实现一致，独立准确率以人工抽检结论为准。",
        "",
    ]
    (ROOT / "03-shadow-report.md").write_text("\n".join(lines), encoding="utf-8")
    print(json.dumps({"overall": overall, "policies": result["policies"]}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
