#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""修复 pcm_p0 评测数据中的结构字段问题（默认 dry-run）。

处理项：
  1. P5 缺失的条款标题/heading；
  2. clause_key / chunk_key 稳定业务键；
  3. clause/chunk 的 content_hash；
  4. 过期 char_count；
  5. 指向 archived 政策或 disabled chunk 的无效 QA（隔离后删除）。

用法：
  python scripts/repair_p0_eval_quality.py
  python scripts/repair_p0_eval_quality.py --apply
"""
import argparse
import hashlib
import json
import re
import subprocess

P5_TITLES = {
    "第一条": "总则",
    "第二条": "适用范围",
    "第三条": "术语定义",
    "第四条": "小额资金支出审批",
    "第五条": "中等资金支出审批",
    "第六条": "大额资金支出审批",
    "第七条": "关联方交易备案",
    "第八条": "拆分规避审批",
    "第九条": "小额资产处置审批",
    "第十条": "大额资产评估",
    "第十一条": "关联方资产处置",
    "第十二条": "资产出租决策",
    "第十三条": "资源集体发包",
    "第十四条": "发包合同期限",
    "第十五条": "发包收入入账",
    "第十六条": "施行与解释",
    "第十七条": "测试声明",
}

CN_DIGITS = {"零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
             "五": 5, "六": 6, "七": 7, "八": 8, "九": 9}
CN_UNITS = {"十": 10, "百": 100}
ARTICLE = re.compile(r"第([0-9０-９一二三四五六七八九十百零〇两]+)条")


def psql(container, db, sql, *, tuples=True, stdin=False):
    cmd = ["docker", "exec"]
    if stdin:
        cmd.append("-i")
    cmd += [container, "psql", "-v", "ON_ERROR_STOP=1", "-U", "pcm", "-d", db]
    cmd += ["-At"] if tuples else []
    if stdin:
        p = subprocess.run(cmd, input=sql.encode("utf-8"), capture_output=True, check=True)
    else:
        cmd += ["-c", sql]
        p = subprocess.run(cmd, capture_output=True, check=True)
    return p.stdout.decode("utf-8").strip()


def cn_to_int(text):
    s = text.strip().replace(" ", "")
    s = "".join(str(ord(c) - ord("０")) if "０" <= c <= "９" else c for c in s)
    if s.isdigit():
        return int(s)
    section = 0
    number = 0
    for ch in s:
        if ch in CN_DIGITS:
            number = CN_DIGITS[ch]
        elif ch in CN_UNITS:
            unit = CN_UNITS[ch]
            if number == 0:
                number = 1
            section += number * unit
            number = 0
        else:
            return None
    return section + number


def normalize_no(clause_no):
    if not clause_no:
        return ""
    text = re.sub(r"\s+", "", clause_no)

    def repl(m):
        value = cn_to_int(m.group(1))
        return "第" + str(value) + "条" if value is not None else m.group(0)

    return ARTICLE.sub(repl, text)


def sha256(text):
    return hashlib.sha256((text or "").encode("utf-8")).hexdigest()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--container", default="pcm-postgres")
    ap.add_argument("--db", default="pcm_p0")
    ap.add_argument("--apply", action="store_true")
    args = ap.parse_args()

    clauses = json.loads(psql(args.container, args.db, """
        SELECT coalesce(json_agg(json_build_object(
          'id', id, 'policy_id', policy_id, 'clause_no', clause_no,
          'title', title, 'content', content
        ) ORDER BY policy_id, id), '[]') FROM clause WHERE status='active'
    """))
    chunks = json.loads(psql(args.container, args.db, """
        SELECT coalesce(json_agg(json_build_object(
          'id', id, 'policy_id', policy_id, 'clause_id', clause_id,
          'part_no', part_no, 'heading', heading, 'content', content,
          'char_count', char_count, 'chunk_key', chunk_key, 'content_hash', content_hash
        ) ORDER BY policy_id, seq, id), '[]') FROM policy_chunk WHERE enabled
    """))

    occurrences = {}
    clause_keys = {}
    title_updates = {}
    for c in clauses:
        normalized = normalize_no(c["clause_no"])
        occurrences[(c["policy_id"], normalized)] = occurrences.get((c["policy_id"], normalized), 0) + 1
        key = f"{c['policy_id']}:{normalized}:{occurrences[(c['policy_id'], normalized)]}"
        clause_keys[c["id"]] = key
        if c["policy_id"] == 5:
            title = P5_TITLES.get(c["clause_no"].strip())
            if title and title != (c["title"] or "").strip():
                title_updates[c["id"]] = title

    sql = ["BEGIN;"]
    sql.append("""
        CREATE TABLE IF NOT EXISTS policy_qa_quarantine_20261202
          (LIKE policy_qa INCLUDING ALL);
        ALTER TABLE policy_qa_quarantine_20261202
          ADD COLUMN IF NOT EXISTS quarantine_reason TEXT;
        ALTER TABLE policy_qa_quarantine_20261202
          ADD COLUMN IF NOT EXISTS quarantined_at TIMESTAMPTZ NOT NULL DEFAULT now();
    """)

    for c in clauses:
        key = clause_keys[c["id"]]
        title = title_updates.get(c["id"])
        if title:
            sql.append("UPDATE clause SET title=%s, clause_key=%s, content_hash=%s WHERE id=%s;" % (
                q(title), q(key), q(sha256(c["content"])), c["id"]))
        else:
            sql.append("UPDATE clause SET clause_key=%s, content_hash=%s WHERE id=%s;" % (
                q(key), q(sha256(c["content"])), c["id"]))

    for k in chunks:
        clause_id = k["clause_id"]
        if clause_id is None or clause_id not in clause_keys:
            continue
        chunk_key = f"{clause_keys[clause_id]}:p{k['part_no'] or 1}"
        heading = k["heading"] or ""
        if k["policy_id"] == 5:
            # title 在上面的 clause 更新里；P5 chunk heading 由 clause title 生成
            clause = next((c for c in clauses if c["id"] == clause_id), None)
            title = title_updates.get(clause_id) or (clause or {}).get("title")
            if title:
                heading = f"{clause['clause_no']}（{title}）"
        sql.append(
            "UPDATE policy_chunk SET chunk_key=%s, heading=%s, char_count=%s, content_hash=%s WHERE id=%s;" % (
                q(chunk_key), q(heading), len(k["content"] or ""), q(sha256(k["content"])), k["id"]))

    sql.append("""
        INSERT INTO policy_qa_quarantine_20261202
          (id, policy_id, chunk_id, question, answer, source, created_at, quarantine_reason)
        SELECT qa.id, qa.policy_id, qa.chunk_id, qa.question, qa.answer, qa.source, qa.created_at,
               CASE WHEN p.status='archived' THEN 'archived_policy'
                    ELSE 'chunk_missing_or_disabled' END
        FROM policy_qa qa
        JOIN policy p ON p.id=qa.policy_id
        WHERE qa.chunk_id IS NULL
           OR p.status='archived'
           OR NOT EXISTS (SELECT 1 FROM policy_chunk c WHERE c.id=qa.chunk_id AND c.enabled=true)
        ON CONFLICT (id) DO NOTHING;

        DELETE FROM policy_qa qa
        USING policy_qa_quarantine_20261202 q
        WHERE qa.id=q.id;

        COMMIT;
    """)

    body = "\n".join(sql)
    print(f"clauses={len(clauses)} chunks={len(chunks)} titles_to_fill={len(title_updates)}")
    print(f"qa_to_quarantine={psql(args.container, args.db, """
        SELECT count(*) FROM policy_qa qa JOIN policy p ON p.id=qa.policy_id
        WHERE qa.chunk_id IS NULL OR p.status='archived'
           OR NOT EXISTS (SELECT 1 FROM policy_chunk c WHERE c.id=qa.chunk_id AND c.enabled=true)
    """)}")
    if not args.apply:
        print("DRY RUN only; add --apply to write.")
        return
    psql(args.container, args.db, body, stdin=True)
    print("APPLIED p0 data quality repairs.")


def q(value):
    if value is None:
        return "NULL"
    return "'" + str(value).replace("'", "''") + "'"


if __name__ == "__main__":
    main()
