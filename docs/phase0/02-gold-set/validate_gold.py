#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Phase 0 结构金标不变式校验（一次性脚本）。"""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent
FILES = [
    "annotations-16-gold.jsonl",
    "annotations-17-gold.jsonl",
    "annotations-20-gold.jsonl",
    "annotations-18-holdout.jsonl",
    "annotations-19-reference.jsonl",
]


def psql_json(sql: str):
    cmd = ["docker", "exec", "pcm-postgres", "psql", "-U", "pcm", "-d", "pcm", "-t", "-A", "-c", sql]
    p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8")
    if p.returncode != 0:
        raise RuntimeError(p.stderr.strip() or "psql failed")
    raw = p.stdout.strip()
    return json.loads(raw) if raw else []


def main():
    clauses = psql_json("""
        SELECT json_agg(row_to_json(t)) FROM (
          SELECT c.id, c.content FROM clause c
          WHERE c.policy_id IN (16,17,18,19,20) AND c.status = 'active'
        ) t;
    """)
    content_by_id = {
        c["id"]: (c.get("content") or "").replace("\r\n", "\n").replace("\r", "\n")
        for c in clauses
    }
    errors = []
    total = 0
    for name in FILES:
        path = ROOT / name
        if not path.exists():
            errors.append(f"missing file: {name}")
            continue
        keys = set()
        for line_no, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if not line.strip():
                continue
            total += 1
            row = json.loads(line)
            cid = row["clause_id"]
            content = content_by_id.get(cid)
            if content is None:
                errors.append(f"{name}:{line_no} unknown clause_id={cid}")
                continue
            start, end = row["char_start"], row["char_end"]
            if not (0 <= start < end <= len(content)):
                errors.append(f"{name}:{line_no} bad range {start}:{end}")
                continue
            if content[start:end] != row["text"]:
                errors.append(f"{name}:{line_no} text mismatch node={row['node_key']}")
            if not row["text"].strip():
                errors.append(f"{name}:{line_no} empty text node={row['node_key']}")
            key = (row["policy_id"], row["node_key"])
            if key in keys:
                errors.append(f"{name}:{line_no} duplicate node_key={row['node_key']}")
            keys.add(key)
            for e in row.get("edges") or []:
                s, t = e.get("from_char_start"), e.get("from_char_end")
                if s is not None and t is not None and not (0 <= s < t <= len(row["text"])):
                    errors.append(f"{name}:{line_no} bad edge range node={row['node_key']}")

    report = {
        "files": FILES,
        "rows": total,
        "errors": errors,
        "ok": not errors,
    }
    (ROOT / "validation-report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(json.dumps({"rows": total, "errors": len(errors), "ok": not errors}, ensure_ascii=False))
    for e in errors[:20]:
        print("ERROR:", e)
    if errors:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
