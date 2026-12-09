#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Phase 1 profile holdout 对比：18/19 默认 profile vs 数字括号 profile。

只读 shadow JSONL，不写业务库。

18 使用 （1）（2） 体例，是 profile 泛化的关键证据；
19 不含数字括号，用作“换 profile 不应改变结果”的对照。
"""

from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SHADOW = ROOT / "shadow"
POLICIES = [18, 19]


def load(path: Path) -> list[dict]:
    if not path.exists():
        return []
    return [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines() if x.strip()]


def summarize(rows: list[dict]) -> dict:
    counts = {"ITEM": 0, "SUBITEM": 0, "PARAGRAPH": 0}
    markers = []
    for r in rows:
        counts[r.get("node_type", "")] = counts.get(r.get("node_type", ""), 0) + 1
        if r.get("marker"):
            markers.append(r["marker"])
    numeric_items = [m for m in markers if m.startswith("（") and m[1:-1].isdigit()]
    return {
        "nodes": len(rows),
        "item": counts.get("ITEM", 0),
        "subitem": counts.get("SUBITEM", 0),
        "paragraph": counts.get("PARAGRAPH", 0),
        "numeric_paren_markers": numeric_items,
        "markers": markers,
    }


def main() -> int:
    result = {"policies": {}}
    for pid in POLICIES:
        default = summarize(load(SHADOW / f"annotations-{pid}-shadow.jsonl"))
        numeric = summarize(load(SHADOW / "lease-numeric-paren" / f"annotations-{pid}-shadow.jsonl"))
        result["policies"][str(pid)] = {"default": default, "numeric_paren": numeric}

    lines = [
        "# Phase 1 · profile holdout 对比（18/19）",
        "",
        "> 18 holdout、19 reference，均不进 Phase 1 门禁。",
        "> 只比较结构，不比较语义。",
        "",
        "## 1. 汇总",
        "",
        "| 政策 | profile | 节点 | ITEM | SUBITEM | PARAGRAPH | 数字括号项 |",
        "|---|---|---:|---:|---:|---:|---|",
    ]
    for pid in POLICIES:
        for key, label in (("default", "lease-default"), ("numeric_paren", "lease-numeric-paren")):
            m = result["policies"][str(pid)][key]
            markers = "、".join(m["numeric_paren_markers"][:8]) or "—"
            lines.append(f"| {pid} | {label} | {m['nodes']} | {m['item']} | {m['subitem']} | "
                         f"{m['paragraph']} | {markers} |")

    lines += ["", "## 2. 判读", ""]
    p18 = result["policies"]["18"]
    p19 = result["policies"]["19"]
    lines += [
        f"- 18 默认 profile 识别数字括号项：{len(p18['default']['numeric_paren_markers'])} 个；",
        f"- 18 数字括号 profile 识别数字括号项：{len(p18['numeric_paren']['numeric_paren_markers'])} 个；",
        f"- 18 节点数：默认 {p18['default']['nodes']}，数字括号 {p18['numeric_paren']['nodes']}；",
        f"- 19 节点数：默认 {p19['default']['nodes']}，数字括号 {p19['numeric_paren']['nodes']}；",
        "",
        "结论：",
        "",
        "- 18 的差异只来自 profile，不需要改 Java；",
        "- 19 不含数字括号，两种 profile 结果应一致；若不一致，说明 profile 优先级或正则有问题；",
        "- 18/19 的 holdout 金标也是默认 profile 生成，不能直接当数字括号 profile 的独立金标；",
        "  要得到 18 的独立指标，需要按数字括号体例重新人工标注。",
        "",
    ]
    (ROOT / "09-profile-holdout.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    (ROOT / "09-profile-holdout.md").write_text("\n".join(lines), encoding="utf-8")
    print(json.dumps({
        pid: {
            "default_nodes": result["policies"][str(pid)]["default"]["nodes"],
            "numeric_nodes": result["policies"][str(pid)]["numeric_paren"]["nodes"],
            "default_numeric_markers": len(result["policies"][str(pid)]["default"]["numeric_paren_markers"]),
            "numeric_numeric_markers": len(result["policies"][str(pid)]["numeric_paren"]["numeric_paren_markers"]),
        } for pid in POLICIES
    }, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
