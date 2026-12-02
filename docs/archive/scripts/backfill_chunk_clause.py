#!/usr/bin/env python3
"""回填 policy_chunk.clause_id（一次性维护脚本，默认 dry-run）。

适用场景：B1a 之前由旧切分器生成的分片没有 clause_id，P0 问答引用缺少条号。
匹配规则：
  1. 只处理 unit_type='clause' 且 clause_id IS NULL 的分片；
  2. 从 heading/content 开头提取“第X条”，中文数字与阿拉伯数字统一归一化；
  3. 同政策下条号唯一 → 直接关联；
  4. 条号重复 → 用内容包含关系消歧，仍不唯一则跳过；
  5. 没有条号（章节、前言、表格文本）不处理。

用法：
  python scripts/backfill_chunk_clause.py                    # dry-run
  python scripts/backfill_chunk_clause.py --apply            # 写库
  python scripts/backfill_chunk_clause.py --db pcm_p0 --apply
"""
import argparse
import os
import re
import subprocess

CN_DIGITS = {
    "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
    "五": 5, "六": 6, "七": 7, "八": 8, "九": 9,
}
CN_UNITS = {"十": 10, "百": 100}
NO_RE = re.compile(r"第\s*([0-9０-９一二三四五六七八九十百零〇两]+)\s*条")
NO_PREFIX_RE = re.compile(r"^第\s*[0-9０-９一二三四五六七八九十百零〇两]+\s*条")


def mysql(container: str, user: str, password: str, db: str, sql: str) -> list[list[str]]:
    cmd = [
        "docker", "exec", container, "mysql", f"-u{user}", f"-p{password}",
        "--default-character-set=utf8mb4", "-B", "-N", db, "-e", sql,
    ]
    out = subprocess.run(cmd, capture_output=True, check=True).stdout.decode("utf-8")
    return [line.split("\t") for line in out.splitlines() if line.strip()]


def cn_to_int(s: str):
    s = s.strip().replace(" ", "")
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


def norm_no(text: str):
    m = NO_RE.search(text or "")
    return cn_to_int(m.group(1)) if m else None


def squash(s: str) -> str:
    return re.sub(r"\s+", "", s or "")


def without_no_prefix(s: str) -> str:
    return NO_PREFIX_RE.sub("", s or "")


def one_line(column: str) -> str:
    return (f"REPLACE(REPLACE(REPLACE({column}, CHAR(13), ' '), "
            f"CHAR(10), ' '), CHAR(9), ' ')")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--container", default=os.getenv("PCM_MYSQL_CONTAINER", "pcm-mysql"))
    ap.add_argument("--db", default=os.getenv("PCM_MYSQL_DB", "pcm"))
    ap.add_argument("--user", default=os.getenv("PCM_MYSQL_USER", "pcm"))
    ap.add_argument("--password", default=os.getenv("PCM_MYSQL_PASSWORD", "pcm123456"))
    ap.add_argument("--apply", action="store_true", help="写入 clause_id；默认只打印")
    args = ap.parse_args()

    clauses = []
    for row in mysql(args.container, args.user, args.password, args.db,
                     f"SELECT id, policy_id, clause_no, {one_line('content')} FROM clause"):
        clauses.append({
            "id": int(row[0]), "policy_id": int(row[1]), "no": row[2],
            "n": norm_no(row[2]), "content": squash(without_no_prefix(row[3])),
        })

    by_key = {}
    for c in clauses:
        if c["n"] is not None:
            by_key.setdefault((c["policy_id"], c["n"]), []).append(c)

    chunks = []
    rows = mysql(args.container, args.user, args.password, args.db,
                 "SELECT id, policy_id, part_no, "
                 f"{one_line('heading')}, {one_line('content')} "
                 "FROM policy_chunk WHERE clause_id IS NULL AND unit_type='clause' "
                 "ORDER BY policy_id, id")
    for row in rows:
        chunks.append({
            "id": int(row[0]), "policy_id": int(row[1]), "part_no": row[2],
            "heading": row[3], "content": row[4],
        })

    links = []
    skipped = []
    for k in chunks:
        n = norm_no(k["heading"])
        if n is None:
            n = norm_no(k["content"][:80])
        if n is None:
            skipped.append((k, "no clause number"))
            continue

        candidates = by_key.get((k["policy_id"], n), [])
        if not candidates:
            skipped.append((k, f"no clause with number {n}"))
            continue

        content = squash(without_no_prefix(k["content"]))
        matched = [c for c in candidates
                   if c["content"] and (c["content"] in content or content in c["content"])]
        if len(matched) == 1:
            links.append((k, matched[0]))
        elif len(matched) > 1:
            skipped.append((k, f"ambiguous containment: clauses {[c['id'] for c in matched]}"))
        elif len(candidates) == 1:
            # 条号唯一，正文可能因编辑/截断不完全一致，仍以条号为准
            links.append((k, candidates[0]))
        else:
            skipped.append((k, f"number {n} has {len(candidates)} clauses; no content match"))

    print(f"orphan clause chunks={len(chunks)} links={len(links)} skipped={len(skipped)}")
    for k, c in links:
        print(f"LINK chunk={k['id']} policy={k['policy_id']} part={k['part_no']} "
              f"-> clause={c['id']} ({c['no']})")
    for k, reason in skipped:
        print(f"SKIP chunk={k['id']} policy={k['policy_id']} "
              f"heading={k['heading'][:30]!r}: {reason}")

    if not args.apply:
        print("\nDRY RUN only; add --apply to write clause_id.")
        return

    statements = ["START TRANSACTION;"]
    for k, c in links:
        statements.append(
            f"UPDATE policy_chunk SET clause_id={c['id']} "
            f"WHERE id={k['id']} AND clause_id IS NULL;"
        )
    statements.append("COMMIT;")
    subprocess.run(
        ["docker", "exec", "-i", args.container, "mysql", f"-u{args.user}",
         f"-p{args.password}", "--default-character-set=utf8mb4", args.db],
        input=("\n".join(statements) + "\n").encode("utf-8"), check=True,
    )
    print(f"\nAPPLIED {len(links)} links.")


if __name__ == "__main__":
    main()
