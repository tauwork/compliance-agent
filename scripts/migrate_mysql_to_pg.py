#!/usr/bin/env python3
"""MySQL 8 → PostgreSQL 16 业务数据整体搬迁（A 阶段）。

原则：
  1) 显式表/列映射，不用 mysqldump 直接灌；
  2) 保持原 ID；目标库先 TRUNCATE ... RESTART IDENTITY，再全量写入；
  3) 类型按目标 PG 列类型转换：BOOLEAN / 日期零值 / JSON(TEXT) 原样；
  4) 写完后逐表 setval，避免新插入主键冲突；
  5) 不处理 pcm_baseline（V13 冻结库，A 阶段不迁）。

依赖：pymysql、psycopg2。
用法：
  python scripts/migrate_mysql_to_pg.py --db pcm --truncate
  python scripts/migrate_mysql_to_pg.py --db pcm_p0 --truncate
  python scripts/migrate_mysql_to_pg.py --all --truncate

连接参数全部可用环境变量覆盖：
  MYSQL_HOST/MYSQL_PORT/MYSQL_USER/MYSQL_PASSWORD
  PG_HOST/PG_PORT/PG_USER/PG_PASSWORD
"""
import argparse
import os
import re
import sys
from datetime import date, datetime
from decimal import Decimal

import pymysql
import psycopg2
from psycopg2.extras import execute_values

BATCH = 1000
ZERO_DATE_RE = re.compile(r"^0000-00-00")

# 显式表清单；顺序不影响（没有外键），但保持稳定便于日志核对。
TABLES = [
    "policy_category",
    "policy_library",
    "policy",
    "clause",
    "obligation",
    "control_point",
    "rule",
    "declaration",
    "precheck_opinion",
    "risk_event",
    "remediation_ticket",
    "audit_log",
    "llm_call_log",
    "agent_analysis",
    "guarantee_declaration",
    "lease_declaration",
    "inspection_run",
    "inspection_finding",
    "policy_chunk",
    "policy_qa",
    "policy_source_file",
    "sys_role",
    "sys_user",
    "sys_role_menu",
    "sys_role_library",
    "agent_conversation",
    "agent_message",
    "sys_model_provider",
]

# 每张表的列顺序与 PG schema 一致（information_schema 的 ordinal_position）。
# id 放最前，便于按 id 排序与序列重置。
COLUMNS = {
    "policy_category": ["id", "name", "created_at"],
    "policy_library": ["id", "category_id", "name", "description", "created_at"],
    "policy": ["id", "title", "doc_no", "issuer", "effect_date", "version", "status",
               "source_text", "created_at", "updated_at", "library_id", "expire_date",
               "source_type", "source_file_id", "content_hash", "content_simhash"],
    "clause": ["id", "policy_id", "clause_no", "content", "clause_type", "revised_by",
               "created_at", "page_no", "locator", "clause_key", "title", "path",
               "content_hash", "status"],
    "obligation": ["id", "clause_id", "description", "dept", "threshold", "deadline",
                   "revised_by", "created_at"],
    "control_point": ["id", "obligation_id", "biz_stage", "check_mode", "bind_fields", "created_at"],
    "rule": ["id", "code", "name", "severity", "dsl", "clause_ref", "clause_id", "status",
             "enabled", "version", "created_at", "updated_at", "scenario"],
    "declaration": ["id", "decl_no", "asset_name", "asset_category", "book_value",
                    "appraised_value", "assessment_date", "disposal_mode", "exemption",
                    "resolution_no", "listing_price", "deal_price", "submitter", "status",
                    "created_at"],
    "precheck_opinion": ["id", "declaration_id", "result", "hits", "created_at", "scenario"],
    "risk_event": ["id", "event_ref", "rule_code", "rule_name", "severity", "summary",
                   "detail", "status", "created_at"],
    "remediation_ticket": ["id", "risk_event_id", "title", "description", "suggestion",
                           "status", "assignee", "history", "created_at", "updated_at"],
    "audit_log": ["id", "event_id", "ts", "biz_type", "action", "entity_ref", "payload",
                  "prev_hash", "hash"],
    "llm_call_log": ["id", "model", "purpose", "prompt_masked", "response", "latency_ms",
                     "created_at", "prompt_tokens", "completion_tokens", "total_tokens",
                     "user_id", "success"],
    "agent_analysis": ["id", "risk_event_id", "result", "suggestion", "model", "status",
                       "created_at"],
    "guarantee_declaration": ["id", "decl_no", "guarantor", "guaranteeee", "guarantee_type",
                              "guarantee_amount", "balance_ratio", "guaranteeee_rating",
                              "is_holding_sub", "counter_guarantee", "resolution_no",
                              "submitter", "status", "created_at"],
    "lease_declaration": ["id", "decl_no", "asset_name", "asset_type", "pricing_mode",
                          "lease_term_months", "monthly_rent", "market_rent_ref",
                          "is_renewal", "resolution_no", "submitter", "status", "created_at"],
    "inspection_run": ["id", "scenario", "scanned", "hit_decls", "red_count", "yellow_count",
                       "pass_count", "new_risks", "created_at"],
    "inspection_finding": ["id", "run_id", "scenario", "decl_no", "subject", "result",
                           "hits", "form_snapshot"],
    "policy_chunk": ["id", "policy_id", "seq", "heading", "content", "char_count", "enabled",
                     "created_at", "page_no", "locator", "chunk_key", "clause_id", "unit_type",
                     "part_no", "path", "revised_by", "content_hash"],
    "policy_qa": ["id", "policy_id", "chunk_id", "question", "answer", "source", "created_at"],
    "policy_source_file": ["id", "policy_id", "library_id", "file_hash", "parser_version",
                           "original_name", "mime_type", "size_bytes", "storage_path",
                           "source_type", "parse_status", "page_count", "char_count",
                           "clause_hint_ratio", "ocr_confidence", "draft_title", "draft_doc_no",
                           "draft_issuer", "draft_effect_date", "draft_expire_date",
                           "text_content", "blocks_json", "error_message", "created_at",
                           "updated_at", "ocr_state", "ocr_engine", "ocr_pages_total",
                           "ocr_pages_done", "ocr_message", "ocr_started_at", "ocr_finished_at"],
    "sys_role": ["id", "code", "name", "remark", "created_at"],
    "sys_user": ["id", "username", "display_name", "role_id", "enabled", "created_at"],
    "sys_role_menu": ["id", "role_id", "menu_key"],
    "sys_role_library": ["id", "role_id", "library_id"],
    "agent_conversation": ["id", "user_id", "title", "message_count", "created_at",
                           "updated_at", "deleted"],
    "agent_message": ["id", "conversation_id", "role", "content", "sources", "mode",
                      "latency_ms", "created_at"],
    "sys_model_provider": ["id", "name", "provider", "base_url", "api_key", "chat_model",
                           "reasoner_model", "timeout_seconds", "enabled", "is_default",
                           "remark", "last_test_at", "last_test_ok", "last_test_ms",
                           "created_at", "updated_at"],
}


def quote_ident(name):
    return '"' + name.replace('"', '""') + '"'


def mysql_ident(name):
    return "`" + name.replace("`", "``") + "`"


def mysql_conn(db):
    return pymysql.connect(
        host=os.getenv("MYSQL_HOST", "127.0.0.1"),
        port=int(os.getenv("MYSQL_PORT", "3306")),
        user=os.getenv("MYSQL_USER", "pcm"),
        password=os.getenv("MYSQL_PASSWORD", "pcm123456"),
        database=db,
        charset="utf8mb4",
        use_unicode=True,
        autocommit=False,
    )


def pg_conn(db):
    return psycopg2.connect(
        host=os.getenv("PG_HOST", "127.0.0.1"),
        port=int(os.getenv("PG_PORT", "5433")),
        user=os.getenv("PG_USER", "pcm"),
        password=os.getenv("PG_PASSWORD", "pcm123456"),
        dbname=db,
    )


def pg_column_types(cur):
    cur.execute("""
        SELECT table_name, column_name,
               data_type,
               is_identity
        FROM information_schema.columns
        WHERE table_schema = 'public'
    """)
    types = {}
    for table, column, dtype, is_identity in cur.fetchall():
        types[(table, column)] = (dtype, is_identity)
    return types


def zero_date_check(my_cur, table, columns):
    """检查 0000-00-00 日期。MySQL 8 严格模式一般不会有，有则映射为 NULL。"""
    date_cols = [c for c in columns if c.endswith("_at") or c.endswith("_date") or c == "ts"]
    if not date_cols:
        return
    cond = " OR ".join(f"CAST({mysql_ident(c)} AS CHAR) LIKE '0000-00-00%'" for c in date_cols)
    my_cur.execute(f"SELECT COUNT(*) FROM {mysql_ident(table)} WHERE {cond}")
    n = my_cur.fetchone()[0]
    if n:
        print(f"  ! {table}: {n} 行含 0000-00-00 日期，将映射为 NULL")


def convert_row(row, columns, types, table):
    out = []
    for col, val in zip(columns, row):
        if isinstance(val, str) and ZERO_DATE_RE.match(val):
            val = None
        dtype, _ = types.get((table, col), ("", "NO"))
        if dtype == "boolean":
            if val is None:
                val = None
            elif isinstance(val, bool):
                val = val
            else:
                val = bool(int(val))
        out.append(val)
    return tuple(out)


def migrate_table(my_conn, pg_conn_, db, table, types, truncate):
    columns = COLUMNS[table]
    my_cur = my_conn.cursor()
    pg_cur = pg_conn_.cursor()

    if truncate:
        pg_cur.execute(f"TRUNCATE TABLE {quote_ident(table)} RESTART IDENTITY")

    zero_date_check(my_cur, table, columns)

    col_sql = ", ".join(quote_ident(c) for c in columns)
    my_col_sql = ", ".join(mysql_ident(c) for c in columns)
    my_cur.execute(f"SELECT {my_col_sql} FROM {mysql_ident(table)} ORDER BY {mysql_ident('id')}")
    rows = my_cur.fetchall()

    if rows:
        values = [convert_row(r, columns, types, table) for r in rows]
        insert_sql = (
            f"INSERT INTO {quote_ident(table)} ({col_sql}) VALUES %s"
        )
        execute_values(pg_cur, insert_sql, values, page_size=BATCH)

    # 重置 identity/序列到 MAX(id)
    pg_cur.execute(
        f"SELECT setval(pg_get_serial_sequence(%s, 'id'), "
        f"COALESCE((SELECT MAX(id) FROM {quote_ident(table)}), 1), "
        f"(SELECT MAX(id) FROM {quote_ident(table)}) IS NOT NULL)",
        (table,),
    )
    last_value = pg_cur.fetchone()[0]
    print(f"  {table:<24} rows={len(rows):>6}  next_id={last_value}")
    return len(rows)


def migrate_db(db, truncate):
    print(f"\n==> {db}")
    my_conn = mysql_conn(db)
    pg_conn_ = pg_conn(db)
    try:
        types = pg_column_types(pg_conn_.cursor())
        my_conn.begin()
        total = 0
        for table in TABLES:
            total += migrate_table(my_conn, pg_conn_, db, table, types, truncate)
        pg_conn_.commit()
        my_conn.rollback()  # 只读
        print(f"  [OK] {db}: {total} 行")
    except Exception:
        pg_conn_.rollback()
        my_conn.rollback()
        raise
    finally:
        my_conn.close()
        pg_conn_.close()


def main():
    ap = argparse.ArgumentParser(description="MySQL → PostgreSQL 业务数据整体搬迁")
    ap.add_argument("--db", choices=["pcm", "pcm_p0"], help="目标库")
    ap.add_argument("--all", action="store_true", help="迁移 pcm 与 pcm_p0")
    ap.add_argument("--truncate", action="store_true",
                    help="迁移前 TRUNCATE ... RESTART IDENTITY（按方案要求应开启）")
    args = ap.parse_args()

    if not args.db and not args.all:
        ap.error("必须指定 --db 或 --all")
    if args.truncate:
        print("[WARN] 目标库业务表将被 TRUNCATE（flyway_schema_history 保留）")
    else:
        print("[INFO] 未开启 --truncate：目标库已有数据会与源数据叠加，仅用于排障")

    dbs = ["pcm", "pcm_p0"] if args.all else [args.db]
    for db in dbs:
        migrate_db(db, args.truncate)
    return 0


if __name__ == "__main__":
    sys.exit(main())
