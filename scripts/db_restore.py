#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把仓库里的干净评测数据快照恢复成一个标准 PostgreSQL 库。

默认行为：
  - 目标库：pcm
  - 快照：db/seed/clean-eval.dump
  - 先备份目标库到 backups/，再恢复到临时库校验，最后替换目标库
  - 如果 pcm-app 正在运行，会先停掉，恢复完成后自动拉起

用法：
  python3 scripts/db_restore.py --yes
  python3 scripts/db_restore.py --db pcm_eval --yes
  python3 scripts/db_restore.py --db pcm_p0 --file db/seed/clean-eval.dump --yes

注意：
  - 这是覆盖操作。默认先备份，但仍建议确认目标库没有尚未备份的数据。
  - 只操作指定的库，不会动同实例的其它库。
  - 快照里已经清空 sys_model_provider.api_key，不含任何 API key。
"""

from __future__ import annotations

import argparse
import hashlib
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_FILE = ROOT / "db" / "seed" / "clean-eval.dump"
DEFAULT_POLICY_FILES = ROOT / "db" / "seed" / "policy-files"
TARGET_POLICY_FILES = ROOT / "policy-files"
BACKUP_DIR = ROOT / "backups"

# clean-eval.dump 的验收计数。换 seed 时同步修改这里，或加 --skip-checks。
EXPECTED = {
    "eval_run": 4,
    "eval_trial": 19,
    "eval_case_result": 1140,
    "policy": 6,
    "policy_chunk": 60,
    "policy_chunk_embedding": 39,
}

IDENT = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")


class RestoreError(RuntimeError):
    pass


def log(msg: str) -> None:
    print(msg, flush=True)


def run(cmd: list[str], *, input_text: str | None = None, timeout: int = 600) -> subprocess.CompletedProcess:
    p = subprocess.run(
        cmd,
        input=input_text,
        text=True,
        capture_output=True,
        timeout=timeout,
        encoding="utf-8",
        errors="replace",
    )
    if p.returncode != 0:
        raise RestoreError(
            f"命令失败（{p.returncode}）：{' '.join(cmd)}\n"
            f"stdout:\n{p.stdout[-4000:]}\n"
            f"stderr:\n{p.stderr[-4000:]}"
        )
    return p


def docker_ok() -> None:
    try:
        run(["docker", "version", "--format", "{{.Server.Version}}"], timeout=30)
    except (OSError, subprocess.TimeoutExpired, RestoreError) as e:
        raise RestoreError("Docker 不可用，请先启动 Docker Desktop") from e


def container_running(container: str) -> bool:
    p = subprocess.run(
        ["docker", "inspect", "-f", "{{.State.Running}}", container],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    return p.returncode == 0 and p.stdout.strip().lower() == "true"


def require_container(container: str) -> None:
    if not container_running(container):
        raise RestoreError(
            f"容器 {container} 未运行。先执行：docker compose up -d postgres"
        )


def psql(container: str, user: str, db: str, sql: str, *, admin: bool = False) -> str:
    cmd = [
        "docker", "exec", container,
        "psql", "-U", user, "-d", "postgres" if admin else db,
        "-v", "ON_ERROR_STOP=1", "-tAc", sql,
    ]
    p = run(cmd, timeout=120)
    return p.stdout.strip()


def psql_file(container: str, user: str, db: str, path: str) -> None:
    run([
        "docker", "exec", container,
        "psql", "-U", user, "-d", db, "-v", "ON_ERROR_STOP=1", "-f", path,
    ], timeout=1800)


def qident(name: str) -> str:
    if not IDENT.match(name):
        raise RestoreError(f"非法数据库名：{name}（只允许字母、数字、下划线）")
    return f'"{name}"'


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def verify_seed(path: Path) -> None:
    if not path.is_file():
        raise RestoreError(f"找不到快照文件：{path}")

    sidecar = path.with_name(path.name + ".sha256")
    if sidecar.is_file():
        expected = sidecar.read_text(encoding="utf-8").strip().split()[0].lower()
        log(f"[1/6] 校验快照 sha256 ...")
        actual = sha256_file(path)
        if actual != expected:
            raise RestoreError(
                f"快照 sha256 不匹配：\n  expect={expected}\n  actual={actual}"
            )
        log(f"      OK {actual}")
    else:
        log("[1/6] 未找到 .sha256，跳过快照校验")


def backup_db(container: str, user: str, db: str, backup: Path) -> None:
    BACKUP_DIR.mkdir(parents=True, exist_ok=True)
    tmp = f"/tmp/pcm_restore_backup_{int(time.time())}.dump"
    log(f"[2/6] 备份现有 {db} -> {backup}")
    run([
        "docker", "exec", container,
        "pg_dump", "-U", user, "-d", db, "-Fc",
        "--no-owner", "--no-privileges", "-f", tmp,
    ], timeout=1800)
    run(["docker", "cp", f"{container}:{tmp}", str(backup)], timeout=300)
    run(["docker", "exec", container, "rm", "-f", tmp], timeout=60)
    log(f"      OK {backup} ({backup.stat().st_size} bytes)")


def stop_app(name: str) -> bool:
    p = subprocess.run(
        ["docker", "ps", "-q", "-f", f"name=^/{name}$"],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    if p.returncode != 0 or not p.stdout.strip():
        return False
    log(f"[*] 停止 {name}，避免恢复期间写入")
    run(["docker", "stop", name], timeout=120)
    return True


def start_app(name: str) -> None:
    log(f"[*] 重新启动 {name}")
    p = subprocess.run(
        ["docker", "start", name],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    if p.returncode != 0:
        log(f"      WARN 启动失败：{p.stderr.strip()}")
    else:
        log("      OK")


def table_count(container: str, user: str, db: str, table: str) -> int:
    out = psql(container, user, db, f"SELECT count(*) FROM {table}")
    return int(out or 0)


def verify_counts(container: str, user: str, db: str) -> None:
    log("[4/6] 校验临时库数据 ...")
    bad = []
    for table, expected in EXPECTED.items():
        actual = table_count(container, user, db, table)
        mark = "OK" if actual == expected else "FAIL"
        log(f"      {mark} {table}: {actual} (expect {expected})")
        if actual != expected:
            bad.append(f"{table}={actual}, expect {expected}")
    if bad:
        raise RestoreError("临时库计数不符合预期：" + "; ".join(bad))


def copy_policy_files() -> None:
    if not DEFAULT_POLICY_FILES.is_dir():
        log("[6/6] 无 policy-files 快照，跳过")
        return
    log(f"[6/6] 复制原文文件 -> {TARGET_POLICY_FILES}")
    shutil.copytree(DEFAULT_POLICY_FILES, TARGET_POLICY_FILES, dirs_exist_ok=True)
    log("      OK")


def main() -> int:
    ap = argparse.ArgumentParser(description="恢复干净评测数据到标准 PostgreSQL 库")
    ap.add_argument("--file", default=str(DEFAULT_FILE), help="快照文件（默认 db/seed/clean-eval.dump）")
    ap.add_argument("--db", default="pcm", help="目标库（默认 pcm）")
    ap.add_argument("--container", default="pcm-postgres", help="PostgreSQL 容器名")
    ap.add_argument("--user", default="pcm", help="PostgreSQL 用户")
    ap.add_argument("--app-container", default="pcm-app", help="标准 app 容器名（默认 pcm-app）")
    ap.add_argument("--yes", action="store_true", help="确认覆盖目标库")
    ap.add_argument("--no-backup", action="store_true", help="不备份现有目标库")
    ap.add_argument("--skip-checks", action="store_true", help="跳过计数校验")
    ap.add_argument("--keep-temp", action="store_true", help="保留临时库，便于排查")
    args = ap.parse_args()

    seed = Path(args.file).expanduser().resolve()
    db = args.db
    tmp_db = (db + "_restore_tmp")[:60]
    qident(db)
    qident(tmp_db)

    log("== 干净评测数据恢复 ==")
    log(f"  快照：{seed}")
    log(f"  目标：{db}  (container={args.container}, user={args.user})")
    log(f"  临时：{tmp_db}")
    log("")

    if not args.yes:
        log("这是覆盖操作，未执行。确认后加 --yes 再运行。")
        return 2

    docker_ok()
    require_container(args.container)
    verify_seed(seed)

    target_exists = psql(
        args.container, args.user, "postgres",
        f"SELECT 1 FROM pg_database WHERE datname = '{db}'",
        admin=True,
    ) == "1"

    app_was_running = stop_app(args.app_container)
    replaced = False
    try:
        if target_exists and not args.no_backup:
            stamp = time.strftime("%Y%m%d-%H%M%S")
            backup_db(
                args.container, args.user, db,
                BACKUP_DIR / f"{db}-before-restore-{stamp}.dump",
            )
        elif target_exists:
            log("[2/6] 跳过备份（--no-backup）")
        else:
            log(f"[2/6] 目标库 {db} 不存在，跳过备份")

        log(f"[3/6] 恢复快照到临时库 {tmp_db} ...")
        psql(args.container, args.user, "postgres",
             f'DROP DATABASE IF EXISTS {qident(tmp_db)} WITH (FORCE)',
             admin=True)
        psql(args.container, args.user, "postgres",
             f'CREATE DATABASE {qident(tmp_db)}',
             admin=True)

        remote = f"/tmp/pcm_seed_restore_{int(time.time())}.dump"
        run(["docker", "cp", str(seed), f"{args.container}:{remote}"], timeout=300)
        run([
            "docker", "exec", args.container,
            "pg_restore", "-U", args.user, "-d", tmp_db,
            "--no-owner", "--no-privileges", "--exit-on-error", remote,
        ], timeout=1800)
        run(["docker", "exec", args.container, "rm", "-f", remote], timeout=60)

        if not args.skip_checks:
            verify_counts(args.container, args.user, tmp_db)
        else:
            log("[4/6] 跳过计数校验（--skip-checks）")

        log(f"[5/6] 替换目标库 {db} ...")
        psql(args.container, args.user, "postgres",
             f'DROP DATABASE IF EXISTS {qident(db)} WITH (FORCE)',
             admin=True)
        psql(args.container, args.user, "postgres",
             f'ALTER DATABASE {qident(tmp_db)} RENAME TO {qident(db)}',
             admin=True)
        replaced = True

        copy_policy_files()
        log("")
        log(f"完成：{db} 已恢复。")
        if target_exists and not args.no_backup:
            log(f"旧库备份在 {BACKUP_DIR}，确认无误后可自行清理。")
        log("下一步：docker compose up -d --build app")
        log("前端：cd web && npm install && npm run dev  (http://localhost:5173)")
    except Exception as e:
        log("")
        log(f"恢复失败：{e}")
        if not replaced and not args.keep_temp:
            try:
                psql(args.container, args.user, "postgres",
                     f'DROP DATABASE IF EXISTS {qident(tmp_db)} WITH (FORCE)',
                     admin=True)
            except Exception:
                pass
        raise
    finally:
        if app_was_running:
            start_app(args.app_container)

    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except RestoreError as e:
        print(f"ERROR: {e}", file=sys.stderr)
        raise SystemExit(1)
