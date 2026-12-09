#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Phase 1 shadow 输入导出：clause.content -> base64 TSV。

供 ShadowExportTest 读取；不写业务库。
"""

from __future__ import annotations

import base64
import json
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "shadow" / "input.tsv"
POLICIES = [16, 17, 18, 19, 20]


def psql_json(sql: str):
    cmd = ["docker", "exec", "pcm-postgres", "psql", "-U", "pcm", "-d", "pcm", "-t", "-A", "-c", sql]
    p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8")
    if p.returncode != 0:
        raise RuntimeError(p.stderr.strip() or "psql failed")
    raw = p.stdout.strip()
    return json.loads(raw) if raw else []


def main():
    rows = psql_json("""
        SELECT json_agg(row_to_json(t)) FROM (
          SELECT c.policy_id, c.id AS clause_id, c.clause_key, c.clause_no, c.content
          FROM clause c
          WHERE c.policy_id IN (16,17,18,19,20) AND c.status = 'active'
          ORDER BY c.policy_id, c.id
        ) t;
    """)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    with OUT.open("w", encoding="utf-8", newline="\n") as f:
        for r in rows:
            content = (r.get("content") or "").replace("\r\n", "\n").replace("\r", "\n")
            b64 = base64.b64encode(content.encode("utf-8")).decode("ascii")
            f.write("\t".join([
                str(r["policy_id"]),
                str(r["clause_id"]),
                r.get("clause_key") or "",
                r.get("clause_no") or "",
                b64,
            ]) + "\n")
    print(f"wrote {OUT} rows={len(rows)}")


if __name__ == "__main__":
    main()
