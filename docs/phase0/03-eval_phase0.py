#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Phase 0 baseline 评测脚本（一次性脚本，不是生产解析器）。

读取：
  - docs/phase0/02-gold-set/annotations-{16,17,20}-gold.jsonl
  - 当前 pcm PostgreSQL 的 clause / clause_item

输出：
  - docs/phase0/03-baseline.json
  - docs/phase0/03-baseline-report.md

约束：
  - 不接 rebuild()
  - 不写 clause_item
  - 不写业务库
  - 只读金标和现有解析结果
"""

from __future__ import annotations

import json
import re
import subprocess
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent
GOLD_DIR = ROOT / "02-gold-set"
POLICIES = [16, 17, 20]
FRAGMENT_PATTERNS = [
    re.compile(r"^项、第$"),
    re.compile(r"^项的情形处理[；;]?$"),
    re.compile(r"^项方式"),
    re.compile(r"^项可以"),
    re.compile(r"^项、"),
    re.compile(r"^项$"),
]


def psql_json(sql: str):
    cmd = [
        "docker", "exec", "pcm-postgres",
        "psql", "-U", "pcm", "-d", "pcm", "-t", "-A", "-c", sql,
    ]
    proc = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8")
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.strip() or "psql failed")
    raw = proc.stdout.strip()
    if not raw:
        return []
    return json.loads(raw)


def normalize_content(s: str) -> str:
    return (s or "").replace("\r\n", "\n").replace("\r", "\n")


def norm_no_ws(s: str) -> str:
    return re.sub(r"\s+", "", s or "")


def build_norm_map(content: str):
    """去掉空白后的字符串 + 到原文偏移的映射。"""
    chars = []
    idx = []
    for i, ch in enumerate(content):
        if ch.isspace():
            continue
        chars.append(ch)
        idx.append(i)
    return "".join(chars), idx


def map_item_spans(content: str, items: list[dict]) -> list[dict]:
    norm_content, idx_map = build_norm_map(content)
    cursor = 0
    out = []
    for item in items:
        text = item.get("item_text") or ""
        nt = norm_no_ws(text)
        start = -1
        if nt:
            pos = norm_content.find(nt, cursor)
            if pos < 0:
                pos = norm_content.find(nt)
            if pos >= 0:
                start = idx_map[pos]
                end = idx_map[pos + len(nt) - 1] + 1
                cursor = end
        row = dict(item)
        row["span_start"] = start
        row["span_end"] = end if start >= 0 else -1
        row["mapped"] = start >= 0
        out.append(row)
    return out


def is_fragment(text: str) -> bool:
    t = (text or "").strip()
    if not t:
        return False
    if len(t) <= 2:
        return True
    return any(p.search(t) for p in FRAGMENT_PATTERNS)


def marker_match(item_no: str, gold_marker: str) -> bool:
    """宽松比较当前 item_no 与金标 marker；用于统计编号错位，不做严格相等。"""
    if not gold_marker:
        return True
    a = norm_no_ws(item_no)
    b = norm_no_ws(gold_marker)
    if not a or not b:
        return False
    if a == b or b in a or a in b:
        return True
    # 当前子项（一）1 对金标 1.
    if b.endswith("."):
        return b[:-1] in a
    if b.startswith("（") and b.endswith("）"):
        return b in a
    return False


def greedy_overlap(gold: list[dict], current: list[dict]):
    pairs = []
    for gi, g in enumerate(gold):
        gs, ge = g["char_start"], g["char_end"]
        for ci, c in enumerate(current):
            if not c["mapped"]:
                continue
            cs, ce = c["span_start"], c["span_end"]
            overlap = max(0, min(ge, ce) - max(gs, cs))
            if overlap > 0:
                pairs.append((overlap, gi, ci))
    pairs.sort(reverse=True)
    used_g, used_c = set(), set()
    matched = []
    overlap_sum = 0
    for overlap, gi, ci in pairs:
        if gi in used_g or ci in used_c:
            continue
        used_g.add(gi)
        used_c.add(ci)
        matched.append((gi, ci, overlap))
        overlap_sum += overlap
    return matched, overlap_sum


def evaluate_policy(pid: int, gold_rows: list[dict], clauses: list[dict], items: list[dict]):
    clause_by_id = {c["id"]: c for c in clauses}
    items_by_clause: dict[int, list[dict]] = {}
    for it in items:
        items_by_clause.setdefault(it["clause_id"], []).append(it)

    gold_by_clause: dict[int, list[dict]] = {}
    for g in gold_rows:
        gold_by_clause.setdefault(g["clause_id"], []).append(g)

    totals = {
        "clauses": 0,
        "gold_nodes": 0,
        "current_items": 0,
        "empty_items": 0,
        "fragment_items": 0,
        "unmapped_items": 0,
        "exact_matches": 0,
        "overlap_sum": 0,
        "gold_chars": 0,
        "current_chars": 0,
        "marker_mismatches": 0,
        "marker_checked": 0,
        "gold_edges": 0,
        "current_edges": 0,
        "clauses_zero_items": 0,
    }
    fragments = []
    unmapped = []
    marker_examples = []

    for cid, gold in gold_by_clause.items():
        clause = clause_by_id.get(cid)
        if not clause:
            continue
        totals["clauses"] += 1
        content = normalize_content(clause.get("content") or "")
        current = map_item_spans(content, items_by_clause.get(cid, []))
        totals["gold_nodes"] += len(gold)
        totals["current_items"] += len(current)
        totals["gold_chars"] += sum(max(0, g["char_end"] - g["char_start"]) for g in gold)
        totals["current_chars"] += sum(max(0, c["span_end"] - c["span_start"]) for c in current if c["mapped"])
        totals["gold_edges"] += sum(len(g.get("edges") or []) for g in gold)
        if not current:
            totals["clauses_zero_items"] += 1
        for c in current:
            if not (c.get("item_text") or "").strip():
                totals["empty_items"] += 1
            if is_fragment(c.get("item_text") or ""):
                totals["fragment_items"] += 1
                if len(fragments) < 20:
                    fragments.append({
                        "policy_id": pid,
                        "clause_id": cid,
                        "clause_no": clause.get("clause_no"),
                        "item_no": c.get("item_no"),
                        "text": c.get("item_text"),
                    })
            if not c["mapped"]:
                totals["unmapped_items"] += 1
                if len(unmapped) < 20:
                    unmapped.append({
                        "policy_id": pid,
                        "clause_id": cid,
                        "clause_no": clause.get("clause_no"),
                        "item_no": c.get("item_no"),
                        "text": c.get("item_text"),
                    })

        # exact boundary match
        gold_spans = {(g["char_start"], g["char_end"]) for g in gold}
        current_spans = {(c["span_start"], c["span_end"]) for c in current if c["mapped"]}
        totals["exact_matches"] += len(gold_spans & current_spans)

        # overlap matching + marker mismatch
        matched, overlap_sum = greedy_overlap(gold, current)
        totals["overlap_sum"] += overlap_sum
        for gi, ci, _ in matched:
            g = gold[gi]
            c = current[ci]
            if g.get("marker"):
                totals["marker_checked"] += 1
                if not marker_match(c.get("item_no") or "", g.get("marker") or ""):
                    totals["marker_mismatches"] += 1
                    if len(marker_examples) < 20:
                        marker_examples.append({
                            "policy_id": pid,
                            "clause_id": cid,
                            "clause_no": clause.get("clause_no"),
                            "gold_marker": g.get("marker"),
                            "current_item_no": c.get("item_no"),
                            "gold_text": g.get("text", "")[:60],
                            "current_text": (c.get("item_text") or "")[:60],
                        })

    exact_p = totals["exact_matches"] / totals["current_items"] if totals["current_items"] else 0.0
    exact_r = totals["exact_matches"] / totals["gold_nodes"] if totals["gold_nodes"] else 0.0
    exact_f1 = 2 * exact_p * exact_r / (exact_p + exact_r) if (exact_p + exact_r) else 0.0
    overlap_p = totals["overlap_sum"] / totals["current_chars"] if totals["current_chars"] else 0.0
    overlap_r = totals["overlap_sum"] / totals["gold_chars"] if totals["gold_chars"] else 0.0
    overlap_f1 = 2 * overlap_p * overlap_r / (overlap_p + overlap_r) if (overlap_p + overlap_r) else 0.0

    totals.update({
        "exact_precision": round(exact_p, 4),
        "exact_recall": round(exact_r, 4),
        "exact_f1": round(exact_f1, 4),
        "overlap_precision": round(overlap_p, 4),
        "overlap_recall": round(overlap_r, 4),
        "overlap_f1": round(overlap_f1, 4),
        "fragment_rate": round(totals["fragment_items"] / totals["current_items"], 4) if totals["current_items"] else 0.0,
        "unmapped_rate": round(totals["unmapped_items"] / totals["current_items"], 4) if totals["current_items"] else 0.0,
        "marker_mismatch_rate": round(totals["marker_mismatches"] / totals["marker_checked"], 4) if totals["marker_checked"] else 0.0,
        "reference_resolution": "N/A (current parser has no document_edge)",
    })
    return totals, fragments, unmapped, marker_examples


def main():
    clauses = psql_json("""
        SELECT json_agg(row_to_json(t)) FROM (
          SELECT c.id, c.policy_id, c.clause_key, c.clause_no, c.title, c.content
          FROM clause c
          WHERE c.policy_id IN (16,17,20) AND c.status = 'active'
          ORDER BY c.policy_id, c.id
        ) t;
    """)
    items = psql_json("""
        SELECT json_agg(row_to_json(t)) FROM (
          SELECT ci.id, ci.policy_id, ci.clause_id, ci.item_no, ci.seq, ci.item_text, ci.role, ci.status
          FROM clause_item ci
          WHERE ci.policy_id IN (16,17,20) AND ci.status = 'active'
          ORDER BY ci.policy_id, ci.clause_id, ci.seq
        ) t;
    """)
    retrieval_rows = psql_json("""
        SELECT json_agg(row_to_json(t)) FROM (
          SELECT
            (SELECT count(*) FROM policy_chunk) AS chunks,
            (SELECT count(*) FROM policy_chunk WHERE enabled) AS enabled_chunks,
            (SELECT count(*) FROM policy_chunk WHERE clause_id IS NULL) AS no_clause_chunks,
            (SELECT count(*) FROM policy_chunk_embedding) AS embeddings,
            (SELECT count(*) FROM policy_qa) AS qa
        ) t;
    """)
    retrieval_data = retrieval_rows[0] if retrieval_rows else {}

    result = {
        "phase": "phase0",
        "gold_version": "phase0-v0.1",
        "generated_at": datetime.now().isoformat(timespec="seconds"),
        "source": "pcm PostgreSQL (docker pcm-postgres)",
        "definitions": {
            "exact_boundary": "gold (char_start,char_end) exactly equals current mapped span",
            "overlap_boundary": "greedy one-to-one character overlap; P=overlap/current_chars, R=overlap/gold_chars",
            "fragment_item": "matches known fragment patterns or length <= 2",
            "unmapped_item": "current item text cannot be located in clause.content after whitespace removal",
            "marker_mismatch": "among overlap-matched pairs with a gold marker, current item_no does not contain/equal the marker",
            "reference_resolution": "current parser has no document_edge, so baseline is N/A",
        },
        "policies": {},
        "fragments": [],
        "unmapped": [],
        "marker_examples": [],
        "retrieval_data": retrieval_data,
    }

    overall = None
    for pid in POLICIES:
        gold_rows = [
            json.loads(line)
            for line in (GOLD_DIR / f"annotations-{pid}-gold.jsonl").read_text(encoding="utf-8").splitlines()
            if line.strip()
        ]
        policy_clauses = [c for c in clauses if c["policy_id"] == pid]
        policy_items = [i for i in items if i["policy_id"] == pid]
        metrics, frags, unmapped, markers = evaluate_policy(pid, gold_rows, policy_clauses, policy_items)
        result["policies"][str(pid)] = metrics
        result["fragments"].extend(frags)
        result["unmapped"].extend(unmapped)
        result["marker_examples"].extend(markers)
        if overall is None:
            overall = {k: 0 for k in metrics if isinstance(metrics[k], int)}
        for k in overall:
            overall[k] += metrics[k]

    # overall ratios
    for k in ["exact_precision", "exact_recall", "exact_f1", "overlap_precision", "overlap_recall", "overlap_f1",
              "fragment_rate", "unmapped_rate", "marker_mismatch_rate"]:
        overall.pop(k, None)
    exact_p = overall["exact_matches"] / overall["current_items"] if overall["current_items"] else 0.0
    exact_r = overall["exact_matches"] / overall["gold_nodes"] if overall["gold_nodes"] else 0.0
    exact_f1 = 2 * exact_p * exact_r / (exact_p + exact_r) if (exact_p + exact_r) else 0.0
    overlap_p = overall["overlap_sum"] / overall["current_chars"] if overall["current_chars"] else 0.0
    overlap_r = overall["overlap_sum"] / overall["gold_chars"] if overall["gold_chars"] else 0.0
    overlap_f1 = 2 * overlap_p * overlap_r / (overlap_p + overlap_r) if (overlap_p + overlap_r) else 0.0
    overall.update({
        "exact_precision": round(exact_p, 4),
        "exact_recall": round(exact_r, 4),
        "exact_f1": round(exact_f1, 4),
        "overlap_precision": round(overlap_p, 4),
        "overlap_recall": round(overlap_r, 4),
        "overlap_f1": round(overlap_f1, 4),
        "fragment_rate": round(overall["fragment_items"] / overall["current_items"], 4) if overall["current_items"] else 0.0,
        "unmapped_rate": round(overall["unmapped_items"] / overall["current_items"], 4) if overall["current_items"] else 0.0,
        "marker_mismatch_rate": round(overall["marker_mismatches"] / overall["marker_checked"], 4) if overall["marker_checked"] else 0.0,
        "reference_resolution": "N/A (current parser has no document_edge)",
    })
    result["overall"] = overall

    (ROOT / "03-baseline.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    # Markdown report
    def pct(x):
        return f"{x * 100:.1f}%"

    lines = [
        "# Phase 0 Baseline 报告",
        "",
        f"- 生成时间：{result['generated_at']}",
        f"- 金标版本：{result['gold_version']}",
        f"- 数据源：{result['source']}",
        "- 范围：政策 16 / 17 / 20；18 holdout、19 reference 不计分。",
        "- 说明：本报告是 Phase 0 对照基线，不是发布门禁。",
        "",
        "## 1. 总体指标",
        "",
        "| 指标 | 值 |",
        "|---|---:|",
        f"| 金标节点数 | {overall['gold_nodes']} |",
        f"| 当前 item 数 | {overall['current_items']} |",
        f"| 空 item | {overall['empty_items']} |",
        f"| 碎片 item | {overall['fragment_items']} ({pct(overall['fragment_rate'])}) |",
        f"| 无法映射 item | {overall['unmapped_items']} ({pct(overall['unmapped_rate'])}) |",
        f"| 精确边界 matches | {overall['exact_matches']} |",
        f"| 精确边界 P / R / F1 | {pct(overall['exact_precision'])} / {pct(overall['exact_recall'])} / {pct(overall['exact_f1'])} |",
        f"| 重叠边界 P / R / F1 | {pct(overall['overlap_precision'])} / {pct(overall['overlap_recall'])} / {pct(overall['overlap_f1'])} |",
        f"| 编号错位率 | {pct(overall['marker_mismatch_rate'])} |",
        f"| 引用解析 | {overall['reference_resolution']} |",
        "",
        "## 2. 分政策指标",
        "",
        "| 政策 | 金标节点 | 当前 item | 碎片 | 无法映射 | 精确 F1 | 重叠 F1 | 编号错位率 |",
        "|---|---:|---:|---:|---:|---:|---:|---:|",
    ]
    for pid in POLICIES:
        m = result["policies"][str(pid)]
        lines.append(
            f"| {pid} | {m['gold_nodes']} | {m['current_items']} | {m['fragment_items']} | "
            f"{m['unmapped_items']} | {pct(m['exact_f1'])} | {pct(m['overlap_f1'])} | {pct(m['marker_mismatch_rate'])} |"
        )
    lines += [
        "",
        "## 3. 检索数据完整性（观察项）",
        "",
        "| 项 | 值 |",
        "|---|---:|",
        f"| policy_chunk | {retrieval_data.get('chunks', 'N/A')} |",
        f"| enabled chunk | {retrieval_data.get('enabled_chunks', 'N/A')} |",
        f"| 无 clause_id 的 chunk | {retrieval_data.get('no_clause_chunks', 'N/A')} |",
        f"| policy_chunk_embedding | {retrieval_data.get('embeddings', 'N/A')} |",
        f"| policy_qa | {retrieval_data.get('qa', 'N/A')} |",
        "",
        "说明：本阶段不修检索，只记录当前数据完整性；若 embedding/QA 为空，语义检索和 QA 召回不具备可评条件。",
        "",
        "## 4. 碎片样例",
        "",
    ]
    if result["fragments"]:
        lines += ["| 政策 | 条款 | item_no | 文本 |", "|---|---|---|---|"]
        for f in result["fragments"][:20]:
            text = (f.get("text") or "").replace("|", "\\|").replace("\n", " ")
            lines.append(f"| {f['policy_id']} | {f['clause_no']} | {f['item_no']} | {text} |")
    else:
        lines.append("无。")
    lines += [
        "",
        "## 5. 无法映射 item 样例",
        "",
    ]
    if result["unmapped"]:
        lines += ["| 政策 | 条款 | item_no | 文本 |", "|---|---|---|---|"]
        for f in result["unmapped"][:20]:
            text = (f.get("text") or "").replace("|", "\\|").replace("\n", " ")
            lines.append(f"| {f['policy_id']} | {f['clause_no']} | {f['item_no']} | {text} |")
    else:
        lines.append("无。")
    lines += [
        "",
        "## 6. 编号错位样例",
        "",
    ]
    if result["marker_examples"]:
        lines += ["| 政策 | 条款 | 金标编号 | 当前 item_no | 金标文本 | 当前文本 |", "|---|---|---|---|---|---|"]
        for f in result["marker_examples"][:20]:
            gt = (f.get("gold_text") or "").replace("|", "\\|").replace("\n", " ")
            ct = (f.get("current_text") or "").replace("|", "\\|").replace("\n", " ")
            lines.append(f"| {f['policy_id']} | {f['clause_no']} | {f.get('gold_marker')} | {f.get('current_item_no')} | {gt} | {ct} |")
    else:
        lines.append("无。")
    lines += [
        "",
        "## 7. 解释与限制",
        "",
        "- 金标是机器辅助草稿，关键条款仍需人工抽检；本报告用于 Phase 1 对照，不是发布门禁。",
        "- 当前 `clause_item.char_start/char_end` 为空，item span 由 `item_text` 在 `clause.content` 中反查得到；无法反查的 item 计入 `unmapped`。",
        "- 当前解析器不产出 `document_edge`，所以引用解析基线为 N/A。",
        "- 18 是 holdout，19 是 reference，均未计入本报告。",
        "- 本脚本只读金标和现有解析结果，不接 `rebuild()`，不写 `clause_item`，不写业务库。",
        "",
        "## 8. 结论",
        "",
        f"- 当前精确边界 F1：**{pct(overall['exact_f1'])}**；重叠边界 F1：**{pct(overall['overlap_f1'])}**。",
        f"- 碎片 item：**{overall['fragment_items']}**；无法映射 item：**{overall['unmapped_items']}**。",
        f"- 编号错位率：**{pct(overall['marker_mismatch_rate'])}**。",
        "- 这些数字是 Phase 1 解析器 v1 的对照基线，不是最终目标。",
        "",
    ]
    (ROOT / "03-baseline-report.md").write_text("\n".join(lines), encoding="utf-8")
    print(json.dumps({"overall": overall, "policies": result["policies"]}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
