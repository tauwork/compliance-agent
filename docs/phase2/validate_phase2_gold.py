"""校验 Phase 2 角色金标的结构，不调用解析器，也不打分。"""

import json
import sys
from pathlib import Path

ROLES = {
    "PERMISSION",
    "VIOLATION",
    "OBLIGATION",
    "CONDITION",
    "PROCEDURE",
    "DEFINITION",
    "OPEN_LIST",
    "SCOPE",
    "NARRATIVE",
    "UNRESOLVED",
}
REQUIRED = ["group", "policy_id", "node_key", "node_type", "text", "role", "norm_expected", "rationale"]
ROOT = Path(__file__).resolve().parent / "gold"


def main() -> int:
    files = sorted(ROOT.glob("*.jsonl"))
    if not files:
        print("no gold files")
        return 1
    errors = 0
    rows = 0
    seen = set()
    for path in files:
        for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if not line.strip():
                continue
            rows += 1
            try:
                row = json.loads(line)
            except json.JSONDecodeError as exc:
                print(f"{path.name}:{lineno} json {exc}")
                errors += 1
                continue
            for key in REQUIRED:
                if key not in row or row[key] in ("", None):
                    print(f"{path.name}:{lineno} missing {key}")
                    errors += 1
            if row.get("role") not in ROLES:
                print(f"{path.name}:{lineno} bad role {row.get('role')}")
                errors += 1
            if row.get("role") == "PROVISO":
                print(f"{path.name}:{lineno} PROVISO is an edge, not a role")
                errors += 1
            ident = (row.get("group"), row.get("node_key"))
            if ident in seen:
                print(f"{path.name}:{lineno} duplicate {ident}")
                errors += 1
            seen.add(ident)
            text = row.get("text") or ""
            for field in ("evidence_contains", "also_contains"):
                snippet = row.get(field)
                if snippet and snippet not in text:
                    print(f"{path.name}:{lineno} {field} not in text")
                    errors += 1
            if row.get("norm_expected") is True and not row.get("evidence_contains"):
                print(f"{path.name}:{lineno} norm without evidence snippet")
                errors += 1
            if row.get("fact_field") and row.get("norm_expected") is not True:
                print(f"{path.name}:{lineno} fact on a node that should not have a norm")
                errors += 1
            if not str(row.get("rationale", "")).strip():
                print(f"{path.name}:{lineno} empty rationale")
                errors += 1
    print(f"rows={rows} errors={errors} files={len(files)}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
