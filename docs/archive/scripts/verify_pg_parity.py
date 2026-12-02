#!/usr/bin/env python3
"""MySQL 8 → PostgreSQL 16 搬迁校验（A 阶段 Parity 前的数据门禁）。

校验项（逐库、逐表）：
  1) 行数一致；
  2) MIN(id) / MAX(id) 一致；
  3) 按 id 排序后全列规范化哈希一致（BOOLEAN 0/1 ↔ true/false 归一）；
  4) identity 序列与 MAX(id) 对齐（nextval == max+1，随后恢复）；
  5) 业务口径：policy / clause / enabled policy_chunk 数量。

依赖：pymysql、psycopg2。
用法：
  python scripts/verify_pg_parity.py --db pcm
  python scripts/verify_pg_parity.py --all
"""
import argparse
import hashlib
import json
import os
import sys
from datetime import date, datetime
from decimal import Decimal

# DB 驱动与迁移模块按需导入：--compare-reports 只读 JSON，不要求安装数据库依赖。


def norm(value, is_bool=False):
    if value is None:
        return r"\N"
    if is_bool:
        if isinstance(value, bool):
            return "true" if value else "false"
        return "true" if int(value) else "false"
    if isinstance(value, bool):
        return "true" if value else "false"
    if isinstance(value, datetime):
        return value.isoformat(sep=" ")
    if isinstance(value, date):
        return value.isoformat()
    if isinstance(value, Decimal):
        return format(value, "f")
    if isinstance(value, (bytes, bytearray)):
        return value.hex()
    if isinstance(value, float):
        return repr(value)
    return str(value)


def pg_bool_columns(cur):
    cur.execute("""
        SELECT table_name, column_name
        FROM information_schema.columns
        WHERE table_schema = 'public' AND data_type = 'boolean'
    """)
    out = set()
    for t, c in cur.fetchall():
        out.add((t, c))
    return out


def rows_hash(rows, columns, bool_cols, table):
    h = hashlib.sha256()
    for row in rows:
        parts = [norm(v, (table, c) in bool_cols) for c, v in zip(columns, row)]
        h.update(json.dumps(parts, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
        h.update(b"\n")
    return h.hexdigest()


def fetch_mysql(my_cur, table, columns):
    from migrate_mysql_to_pg import mysql_ident
    col_sql = ", ".join(mysql_ident(c) for c in columns)
    my_cur.execute(f"SELECT {col_sql} FROM {mysql_ident(table)} ORDER BY {mysql_ident('id')}")
    return my_cur.fetchall()


def fetch_pg(pg_cur, table, columns):
    col_sql = ", ".join('"' + c + '"' for c in columns)
    pg_cur.execute(f"SELECT {col_sql} FROM \"{table}\" ORDER BY \"id\"")
    return pg_cur.fetchall()


def check_table(my_cur, pg_cur, table, bool_cols):
    from migrate_mysql_to_pg import COLUMNS
    columns = COLUMNS[table]
    my_rows = fetch_mysql(my_cur, table, columns)
    pg_rows = fetch_pg(pg_cur, table, columns)

    ok = True
    if len(my_rows) != len(pg_rows):
        print(f"  [FAIL] {table}: 行数 {len(my_rows)} != {len(pg_rows)}")
        ok = False

    my_ids = [r[0] for r in my_rows]
    pg_ids = [r[0] for r in pg_rows]
    if (min(my_ids) if my_ids else None) != (min(pg_ids) if pg_ids else None):
        print(f"  [FAIL] {table}: MIN(id) 不一致")
        ok = False
    if (max(my_ids) if my_ids else None) != (max(pg_ids) if pg_ids else None):
        print(f"  [FAIL] {table}: MAX(id) 不一致")
        ok = False

    mh = rows_hash(my_rows, columns, bool_cols, table)
    ph = rows_hash(pg_rows, columns, bool_cols, table)
    if mh != ph:
        print(f"  [FAIL] {table}: 内容哈希不一致 mysql={mh[:12]} pg={ph[:12]}")
        # 打印前 3 处列差异，便于定位
        shown = 0
        for a, b in zip(my_rows, pg_rows):
            for c, va, vb in zip(columns, a, b):
                if norm(va, (table, c) in bool_cols) != norm(vb, (table, c) in bool_cols):
                    print(f"         id={a[0]} 列={c} mysql={va!r} pg={vb!r}")
                    shown += 1
                    break
            if shown >= 3:
                break
        ok = False

    seq = f"pg_get_serial_sequence('{table}', 'id')"
    pg_cur.execute(
        f"SELECT COALESCE((SELECT MAX(id) FROM \"{table}\"), 0), "
        f"COALESCE(pg_get_serial_sequence('{table}', 'id'), '')"
    )
    max_id, seq_name = pg_cur.fetchone()
    if seq_name:
        pg_cur.execute(f"SELECT nextval('{seq_name}')")
        nxt = pg_cur.fetchone()[0]
        if nxt != max_id + 1:
            print(f"  [FAIL] {table}: 序列 nextval={nxt}，期望 {max_id + 1}")
            ok = False
        # nextval 不随事务回滚；立即恢复到 MAX(id)
        pg_cur.execute(
            "SELECT setval(%s, COALESCE((SELECT MAX(id) FROM \"" + table + "\"), 1), "
            "           (SELECT MAX(id) FROM \"" + table + "\") IS NOT NULL)", (seq_name,)
        )

    if ok:
        print(f"  [OK]   {table:<24} rows={len(my_rows):>6} max_id={max_id}")
    return ok


def business_counts(pg_cur):
    pg_cur.execute("SELECT COUNT(*) FROM policy")
    policies = pg_cur.fetchone()[0]
    pg_cur.execute("SELECT COUNT(*) FROM clause")
    clauses = pg_cur.fetchone()[0]
    pg_cur.execute("SELECT COUNT(*) FROM policy_chunk WHERE enabled")
    chunks = pg_cur.fetchone()[0]
    return policies, clauses, chunks


def verify_db(db):
    from migrate_mysql_to_pg import TABLES, mysql_conn, pg_conn
    print(f"\n==> {db}")
    my_conn = mysql_conn(db)
    pg_conn_ = pg_conn(db)
    all_ok = True
    try:
        my_cur = my_conn.cursor()
        pg_cur = pg_conn_.cursor()
        bool_cols = pg_bool_columns(pg_cur)
        for table in TABLES:
            if not check_table(my_cur, pg_cur, table, bool_cols):
                all_ok = False
        pg_conn_.commit()
        p, c, k = business_counts(pg_cur)
        print(f"  业务口径：policy={p}  clause={c}  policy_chunk enabled={k}")
        return all_ok, (p, c, k)
    finally:
        my_conn.close()
        pg_conn_.close()


SOURCE_KEYS = ("policyId", "clauseId", "chunkId", "qaId", "clauseNo",
               "unitType", "partNo", "heading", "page")
AGG_KEYS = ("n_cases", "n_recall", "n_refuse", "recall_any", "recall_all",
            "top1_accuracy", "zero_source_on_refuse", "zero_source_on_recall",
            "sources_returned_avg", "sources_distinct_avg", "duplicate_rate",
            "cross_domain_leaks", "forbid_coverage")


def compare_reports(path_mysql, path_pg):
    """逐题比对 sources 的集合与顺序，以及队 A 聚合指标。"""
    a = json.load(open(path_mysql, encoding="utf-8"))
    b = json.load(open(path_pg, encoding="utf-8"))
    pa, pb = a["provenance"], b["provenance"]
    blockers = []
    if pa.get("mode") != pb.get("mode"):
        blockers.append(f"模式不同：{pa.get('mode')} vs {pb.get('mode')}")
    if pa.get("golden_sha256") != pb.get("golden_sha256"):
        blockers.append(f"评测集不同：{pa.get('golden_sha256')} vs {pb.get('golden_sha256')}")
    if pa.get("cases_run") != pb.get("cases_run"):
        blockers.append(f"实跑题数不同：{pa.get('cases_run')} vs {pb.get('cases_run')}")
    if blockers:
        print("拒绝对比：")
        for x in blockers:
            print("  -", x)
        return False

    ra, rb = a["records"], b["records"]
    diffs = []
    for x, y in zip(ra, rb):
        if x["id"] != y["id"]:
            diffs.append(f"{x['id']} vs {y['id']}：题目顺序不一致")
            continue
        sa = [tuple(s.get(k) for k in SOURCE_KEYS) for s in x["sources"]]
        sb = [tuple(s.get(k) for k in SOURCE_KEYS) for s in y["sources"]]
        if sa != sb:
            diffs.append(f"{x['id']}：sources 集合或顺序不一致\n"
                         f"    mysql={sa}\n    pg   ={sb}")
    sa, sb = a["summary"]["A"], b["summary"]["A"]
    agg = [k for k in AGG_KEYS if sa.get(k) != sb.get(k)]

    print(f"逐题比对：{len(ra)} 题，差异 {len(diffs)} 题")
    for d in diffs[:20]:
        print("  [FAIL]", d)
    if agg:
        print("聚合指标不一致：")
        for k in agg:
            print(f"  [FAIL] {k}: mysql={sa.get(k)} pg={sb.get(k)}")
    else:
        print("队 A 聚合指标完全相等：")
        for k in AGG_KEYS:
            print(f"  {k:<26} {sa.get(k)}")

    ok = not diffs and not agg
    print("[PASS] PG parity 逐题一致" if ok else "[FAIL] PG parity 存在差异")
    return ok


def main():
    ap = argparse.ArgumentParser(description="MySQL → PostgreSQL 搬迁校验")
    ap.add_argument("--db", choices=["pcm", "pcm_p0"])
    ap.add_argument("--all", action="store_true")
    ap.add_argument("--compare-reports", nargs=2, metavar=("MYSQL_JSON", "PG_JSON"),
                    help="逐题比对两份评测报告（sources 集合与顺序 + 聚合指标）")
    args = ap.parse_args()

    if args.compare_reports:
        return 0 if compare_reports(*args.compare_reports) else 1

    if not args.db and not args.all:
        ap.error("必须指定 --db、--all 或 --compare-reports")
    dbs = ["pcm", "pcm_p0"] if args.all else [args.db]

    results = {}
    ok_all = True
    for db in dbs:
        ok, counts = verify_db(db)
        results[db] = counts
        ok_all = ok_all and ok

    print("\n=== 汇总 ===")
    for db, (p, c, k) in results.items():
        print(f"  {db}: policy={p} clause={c} enabled_chunk={k}")
    if ok_all:
        print("[PASS] 数据搬迁校验全部通过")
        return 0
    print("[FAIL] 存在差异，禁止进入 Parity")
    return 1


if __name__ == "__main__":
    sys.exit(main())
