#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Phase 0 结构金标生成器（一次性脚本，不是生产解析器）。

输入：当前 pcm PostgreSQL 中的 clause.content
输出：16/17/20 结构金标；18 holdout；19 reference

坐标系：
  - 以 DB 中 clause.content 为原文；
  - 仅把 CRLF/CR 归一为 LF；
  - char_start/char_end 是归一化后 clause.content 的半开区间；
  - 不变式：clause.content[start:end] == node.text

本脚本是“机器辅助金标草稿”，不是 Phase 1 解析器：
  - 只切结构，不标 role / norm / rule；
  - 引用/但书只记边，不生成节点；
  - 关键条款需要人工抽检后再冻结。
"""

from __future__ import annotations

import json
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent
POLICIES = [16, 17, 20]
HOLDOUT_POLICIES = [18]
REFERENCE_POLICIES = [19]
ALL_POLICIES = POLICIES + HOLDOUT_POLICIES + REFERENCE_POLICIES

CN_NUM = {
    "零": 0, "一": 1, "二": 2, "三": 3, "四": 4, "五": 5,
    "六": 6, "七": 7, "八": 8, "九": 9, "十": 10,
}


def psql_json(sql: str):
    """通过 docker exec 读取当前 pcm 库；返回 JSON。"""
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


def cn_to_int(s: str) -> int:
    s = s.strip()
    if not s:
        return 0
    if s.isdigit():
        return int(s)
    if s in CN_NUM:
        return CN_NUM[s]
    # 十一、二十三
    if "十" in s:
        left, _, right = s.partition("十")
        tens = CN_NUM.get(left, 1) if left else 1
        ones = CN_NUM.get(right, 0) if right else 0
        return tens * 10 + ones
    return 0


def normalize_content(s: str) -> str:
    return (s or "").replace("\r\n", "\n").replace("\r", "\n")


def trim_span(content: str, start: int, end: int) -> tuple[int, int]:
    while start < end and content[start].isspace():
        start += 1
    while end > start and content[end - 1].isspace():
        end -= 1
    return start, end


SECTION_RE = re.compile(r"^(\s*)（([一二三四五六七八九十]{1,3})）\s*")
NUMBER_RE = re.compile(r"^(\s*)(\d{1,2})[.、](?!\d)\s*")
ITEM_MARK_RE = re.compile(r"（([一二三四五六七八九十]{1,3})）")
ARTICLE_REF_RE = re.compile(r"第([一二三四五六七八九十百零]{1,8})条")
PROVISO_RE = re.compile(r"(但是?|除[^。；;]{0,40}外)")


def iter_item_refs(text: str):
    """识别（X）项引用，包括“（二）（三）项”这种连续写法。

    只把后面最终跟着“项”的括号标记算作引用；引用是边，不参与切树。
    """
    for m in ITEM_MARK_RE.finditer(text):
        j = m.end()
        while j < len(text) and text[j].isspace():
            j += 1
        # 跳过连续的（X）标记，例如（二）（三）项
        while j < len(text) and text[j] == "（":
            close = text.find("）", j + 1)
            if close < 0:
                break
            j = close + 1
            while j < len(text) and text[j].isspace():
                j += 1
        if j < len(text) and text[j] == "项":
            yield m.group(1), m.start(), m.end()


def build_nodes(clause: dict) -> list[dict]:
    content = normalize_content(clause["content"])
    clause_key = clause.get("clause_key") or f'{clause["policy_id"]}:{clause["clause_no"]}'
    lines = content.splitlines(keepends=True)
    nodes: list[dict] = []
    current: dict | None = None
    root_seq = 0
    sub_seq_by_parent: dict[str, int] = {}
    global_seq = 0

    def finish_current():
        nonlocal current
        if current is None:
            return
        start, end = trim_span(content, current["start"], current["end"])
        if end > start:
            current["start"], current["end"] = start, end
            current["char_start"], current["char_end"] = start, end
            current["text"] = content[start:end]
            nodes.append(current)
        current = None

    def new_node(node_type: str, start: int, end: int, marker: str = "",
                 marker_seq: int | None = None, parent_key: str | None = None,
                 parent_path: str | None = None):
        nonlocal current, root_seq, global_seq
        finish_current()
        if parent_key is None:
            root_seq += 1
            path = f'{"i" if node_type == "ITEM" else "p"}{root_seq}'
        else:
            sub_seq_by_parent[parent_key] = sub_seq_by_parent.get(parent_key, 0) + 1
            path = f"{parent_path}-{sub_seq_by_parent[parent_key]}"
        global_seq += 1
        node_key = f"{clause_key}/{path}"
        current = {
            "policy_id": clause["policy_id"],
            "clause_id": clause["id"],
            "clause_key": clause_key,
            "clause_no": clause.get("clause_no"),
            "node_key": node_key,
            "parent_key": parent_key,
            "node_type": node_type,
            "level": 2 if parent_key else 1,
            "marker": marker,
            "marker_seq": marker_seq,
            "seq": global_seq,
            "path": path,
            "start": start,
            "end": end,
            "text": "",
            "edges": [],
        }

    offset = 0
    for raw_line in lines:
        line_start = offset
        line_end = offset + len(raw_line)
        offset = line_end
        line = raw_line.rstrip("\n")
        if not line.strip():
            finish_current()
            continue

        m = SECTION_RE.match(line)
        if m:
            marker = f"（{m.group(2)}）"
            body_start = line_start + m.end()
            new_node("ITEM", body_start, line_end, marker, cn_to_int(m.group(2)))
            continue

        m = NUMBER_RE.match(line)
        if m:
            marker = f"{m.group(2)}."
            body_start = line_start + m.end()
            # 数字编号的父级：当前 ITEM，或当前 SUBITEM 所属的 ITEM。
            # 不能只看 current 类型，否则 1. 之后 2. 会被误升为 ITEM。
            parent_key = None
            parent_path = None
            if current and current["node_type"] == "ITEM":
                parent_key, parent_path = current["node_key"], current["path"]
            elif current and current["node_type"] == "SUBITEM" and current.get("parent_key"):
                parent_key = current["parent_key"]
                parent_path = next(
                    (n["path"] for n in nodes if n["node_key"] == parent_key), None
                )
            if parent_key and parent_path:
                new_node("SUBITEM", body_start, line_end, marker, int(m.group(2)),
                         parent_key, parent_path)
            else:
                new_node("ITEM", body_start, line_end, marker, int(m.group(2)))
            continue

        # 普通行：如果上一行已经以句末标点结束，则开新 PARAGRAPH；
        # 否则视为当前 ITEM/SUBITEM/PARAGRAPH 的续行。
        if current is None:
            new_node("PARAGRAPH", line_start, line_end)
        else:
            prev = content[current["start"]:current["end"]].rstrip()
            if prev and prev[-1] in "。；;！？":
                new_node("PARAGRAPH", line_start, line_end)
            else:
                current["end"] = line_end

    finish_current()

    # 引用/但书边：只记边，不生成节点。
    marker_to_key = {}
    for n in nodes:
        if n["node_type"] in ("ITEM", "SUBITEM") and n["marker"]:
            marker_to_key[n["marker"]] = n["node_key"]

    for n in nodes:
        text = n["text"]
        edges = []
        seen = set()

        def add_edge(edge_type: str, target_text: str, start: int, end: int,
                     to_node_key: str | None, status: str):
            key = (edge_type, start, end, to_node_key, status)
            if key in seen:
                return
            seen.add(key)
            edges.append({
                "edge_type": edge_type,
                "target_text": target_text,
                "from_char_start": start,
                "from_char_end": end,
                "to_node_key": to_node_key,
                "status": status,
            })

        for num, start, end in iter_item_refs(text):
            marker = f"（{num}）"
            add_edge("REFERENCE", marker, start, end,
                     marker_to_key.get(marker), "RESOLVED" if marker in marker_to_key else "UNRESOLVED")
        for m in ARTICLE_REF_RE.finditer(text):
            add_edge("REFERENCE", m.group(0), m.start(), m.end(), None, "UNRESOLVED")
        for m in PROVISO_RE.finditer(text):
            add_edge("PROVISO", m.group(0), m.start(), m.end(),
                     n.get("parent_key") or n["node_key"], "RESOLVED")
        n["edges"] = edges

    return nodes


def main():
    clauses = psql_json("""
        SELECT json_agg(row_to_json(t)) FROM (
          SELECT c.id, c.policy_id, c.clause_key, c.clause_no, c.title,
                 c.content, c.path, c.page_no
          FROM clause c
          WHERE c.policy_id IN (16,17,18,19,20) AND c.status = 'active'
          ORDER BY c.policy_id, c.id
        ) t;
    """)
    policies = psql_json("""
        SELECT json_agg(row_to_json(t)) FROM (
          SELECT p.id AS policy_id, p.title, p.doc_no, p.effect_date, p.expire_date,
                 psf.file_hash, psf.original_name
          FROM policy p
          LEFT JOIN policy_source_file psf ON psf.id = p.source_file_id
          WHERE p.id IN (16,17,18,19,20)
          ORDER BY p.id
        ) t;
    """)

    by_policy: dict[int, list[dict]] = {}
    for c in clauses:
        by_policy.setdefault(c["policy_id"], []).append(c)

    for pid, items in by_policy.items():
        rows = []
        for c in items:
            rows.extend(build_nodes(c))
        suffix = "gold" if pid in POLICIES else ("holdout" if pid in HOLDOUT_POLICIES else "reference")
        out = ROOT / f"annotations-{pid}-{suffix}.jsonl"
        with out.open("w", encoding="utf-8") as f:
            for r in rows:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
        print(f"wrote {out} rows={len(rows)} clauses={len(items)}")

    manifest = {
        "version": "phase0-v0.2",
        "created_at": "2026-12-08",
        "revised_at": "2026-12-08",
        "revision": "修正数字子项（1. 2. 3.）在第一个子项之后被误标为 ITEM 的类型错误；坐标与文本不变。",
        "source": "pcm PostgreSQL (docker pcm-postgres)",
        "coordinate": "normalized clause.content, half-open [char_start,char_end)",
        "normalization": "CRLF/CR -> LF; no trim before offset; text == content[start:end]",
        "gold_policies": POLICIES,
        "holdout_policies": HOLDOUT_POLICIES,
        "reference_policies": REFERENCE_POLICIES,
        "policies": policies,
        "annotation_fields": [
            "policy_id", "clause_id", "clause_key", "clause_no",
            "node_key", "parent_key", "node_type", "level", "marker", "marker_seq",
            "seq", "char_start", "char_end", "text", "edges"
        ],
        "notes": [
            "机器辅助金标草稿，关键条款需人工抽检后再冻结。",
            "v0.2 修正数字子项类型错误；16 第十一/十二/十五条第 2/4/6 个数字子项不再是 ITEM。",
            "不包含 role / norm / rule。",
            "REFERENCE / PROVISO 只作为 edge，不作为 node。",
            "18 为 holdout，19 为 reference，均不进 Phase 1 门禁。"
        ],
    }
    (ROOT / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print("wrote manifest.json")


if __name__ == "__main__":
    main()
