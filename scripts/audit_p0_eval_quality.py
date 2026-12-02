#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""pcm_p0 评测数据合格性审计（只读）。

用法：
  python scripts/audit_p0_eval_quality.py
  python scripts/audit_p0_eval_quality.py --db pcm_p0
"""
import argparse
import hashlib
import json
import subprocess


def psql(container, db, sql):
    p = subprocess.run(["docker", "exec", container, "psql", "-U", "pcm", "-d", db, "-Atc", sql],
                       capture_output=True, text=True, encoding="utf-8")
    if p.returncode != 0:
        raise RuntimeError(p.stderr)
    return p.stdout.strip()


def scalar(container, db, sql):
    return int(psql(container, db, sql) or 0)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--container", default="pcm-postgres")
    ap.add_argument("--db", default="pcm_p0")
    args = ap.parse_args()

    checks = {}
    def check(name, actual, expected=0):
        checks[name] = {"actual": actual, "expected": expected, "ok": actual == expected}

    check("enabled_without_clause", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk WHERE enabled AND clause_id IS NULL"))
    check("empty_chunk_key", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk WHERE enabled AND (chunk_key IS NULL OR btrim(chunk_key)='')"))
    check("duplicate_chunk_key", scalar(args.container, args.db,
        "SELECT count(*) FROM (SELECT chunk_key FROM policy_chunk WHERE enabled GROUP BY chunk_key HAVING count(*)>1) x"))
    check("empty_clause_key", scalar(args.container, args.db,
        "SELECT count(*) FROM clause WHERE status='active' AND (clause_key IS NULL OR btrim(clause_key)='')"))
    check("duplicate_clause_key", scalar(args.container, args.db,
        "SELECT count(*) FROM (SELECT clause_key FROM clause WHERE status='active' GROUP BY clause_key HAVING count(*)>1) x"))
    check("bad_char_count", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk WHERE enabled AND char_count IS DISTINCT FROM length(content)"))
    check("empty_search_text", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk WHERE enabled AND (search_text IS NULL OR btrim(search_text)='')"))
    check("enabled_without_embedding", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk c WHERE c.enabled AND NOT EXISTS (SELECT 1 FROM policy_chunk_embedding e WHERE e.chunk_id=c.id)"))
    check("heading_eq_content", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk WHERE enabled AND heading=content"))
    check("embed_text_double_heading", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk_embedding e JOIN policy_chunk c ON c.id=e.chunk_id "
        "WHERE left(e.embed_text,length(c.heading))=c.heading "
        "AND strpos(substr(e.embed_text,length(c.heading)+1), c.heading)>0"))
    check("cross_policy_chunk_clause", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk c JOIN clause cl ON cl.id=c.clause_id WHERE c.enabled AND c.policy_id<>cl.policy_id"))
    check("enabled_on_inactive_clause", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk c JOIN clause cl ON cl.id=c.clause_id WHERE c.enabled AND cl.status<>'active'"))
    check("enabled_on_archived_policy", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_chunk c JOIN policy p ON p.id=c.policy_id WHERE c.enabled AND p.status='archived'"))
    check("bad_qa", scalar(args.container, args.db,
        "SELECT count(*) FROM policy_qa qa JOIN policy p ON p.id=qa.policy_id WHERE qa.chunk_id IS NULL OR p.status='archived' OR NOT EXISTS (SELECT 1 FROM policy_chunk c WHERE c.id=qa.chunk_id AND c.enabled)"))
    check("duplicate_clause_no", scalar(args.container, args.db,
        "SELECT count(*) FROM (SELECT policy_id, clause_no FROM clause WHERE status='active' GROUP BY policy_id,clause_no HAVING count(*)>1) x"))
    check("empty_clause_title", scalar(args.container, args.db,
        "SELECT count(*) FROM clause WHERE status='active' AND (title IS NULL OR btrim(title)='')"))

    embeddings = json.loads(psql(args.container, args.db,
        "SELECT coalesce(json_agg(json_build_object("
        "'embed_text',e.embed_text,'content_hash',e.content_hash,"
        "'heading',c.heading,'content',c.content)),'[]') "
        "FROM policy_chunk_embedding e JOIN policy_chunk c ON c.id=e.chunk_id"))
    bad_hash = 0
    stale_text = 0
    for e in embeddings:
        if hashlib.sha256((e["embed_text"] or "").encode("utf-8")).hexdigest() != e["content_hash"]:
            bad_hash += 1
        body = (e["content"] or "").strip()
        heading = (e["heading"] or "").strip()
        expected = body
        if heading and heading != body and not body.startswith(heading) and len(heading) < 100:
            expected = heading + "\n" + body
        if (e["embed_text"] or "") != expected:
            stale_text += 1
    check("embedding_hash_mismatch", bad_hash)
    check("embedding_text_stale", stale_text)

    counts = {}
    for key, sql in {
        "policies": "SELECT count(*) FROM policy",
        "active_policies": "SELECT count(*) FROM policy WHERE status<>'archived'",
        "clauses": "SELECT count(*) FROM clause",
        "chunks_total": "SELECT count(*) FROM policy_chunk",
        "chunks_enabled": "SELECT count(*) FROM policy_chunk WHERE enabled",
        "qa": "SELECT count(*) FROM policy_qa",
        "quarantined_qa": "SELECT CASE WHEN to_regclass('public.policy_qa_quarantine_20261202') IS NULL THEN 0 ELSE (SELECT count(*) FROM policy_qa_quarantine_20261202) END",
        "embeddings": "SELECT count(*) FROM policy_chunk_embedding",
    }.items():
        counts[key] = scalar(args.container, args.db, sql)

    for name, result in checks.items():
        print(f"{'PASS' if result['ok'] else 'FAIL':<5} {name:<30} actual={result['actual']} expected={result['expected']}")
    print("counts", counts)

    failed = [name for name, r in checks.items() if not r["ok"]]
    print("RESULT", "PASS" if not failed else "FAIL " + ",".join(failed))
    raise SystemExit(0 if not failed else 1)


if __name__ == "__main__":
    main()
