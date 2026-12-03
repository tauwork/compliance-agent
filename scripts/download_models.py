#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""下载/复制 bge embedding 与 rerank 模型权重。

特点：
  - 默认从 ModelScope 下载（国内通常更快），失败可切 HuggingFace；
  - 大文件多连接 + Range + 断点续传；
  - 只下必要文件：bge-large 只下 pytorch_model.bin，跳过重复的 model.safetensors；
  - --from-dir 可直接从移动硬盘/内网共享复制，不再走网络；
  - 下载后校验大小和 sha256；文本文件只校验大小（避免换行差异误报）；
  - bge-large 的 .bin 自动转换为 TEI 需要的 model.safetensors。

用法：
  python3 scripts/download_models.py
  python3 scripts/download_models.py --source modelscope --connections 8
  python3 scripts/download_models.py --from-dir /Volumes/models
  python3 scripts/download_models.py --verify-only
  python3 scripts/download_models.py --only embed --prune-bin

首次转换需要：
  python3 -m pip install torch safetensors
"""

from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import json
import math
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "scripts" / "models-manifest.json"
DEFAULT_DEST = ROOT / "models"
CHUNK_THRESHOLD = 32 * 1024 * 1024
SAFETENSORS_MIN = 1024 * 1024 * 1024
USER_AGENT = "compliance-agent-model-downloader/1.0"
HF_ENDPOINT = os.environ.get("HF_ENDPOINT", "https://huggingface.co").rstrip("/")
MODELSCOPE_ENDPOINT = os.environ.get("MODELSCOPE_ENDPOINT", "https://www.modelscope.cn").rstrip("/")


class DownloadError(RuntimeError):
    pass


class RangeUnsupported(DownloadError):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):  # noqa: D401
        return None


def log(msg: str) -> None:
    print(msg, flush=True)


def human(n: float) -> str:
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if n < 1024 or unit == "TB":
            return f"{n:.1f}{unit}" if unit != "B" else f"{int(n)}B"
        n /= 1024
    return f"{n:.1f}TB"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def request(url: str, *, headers: dict | None = None, timeout: int = 60):
    h = {"User-Agent": USER_AGENT}
    if headers:
        h.update(headers)
    return urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=timeout)


def resolve_modelscope(repo: str, path: str) -> str:
    api = (
        f"{MODELSCOPE_ENDPOINT}/api/v1/models/{repo}/repo"
        f"?Revision=master&FilePath={urllib.parse.quote(path, safe='/')}"
    )
    opener = urllib.request.build_opener(NoRedirect)
    try:
        with opener.open(urllib.request.Request(api, headers={"User-Agent": USER_AGENT}), timeout=60) as r:
            return r.geturl()
    except urllib.error.HTTPError as e:
        if e.code in (301, 302, 303, 307, 308):
            loc = e.headers.get("Location")
            if loc:
                return urllib.parse.urljoin(api, loc)
        raise DownloadError(f"ModelScope 解析失败 {e.code}: {api}") from e


def resolve_hf(repo: str, revision: str, path: str) -> str:
    url = f"{HF_ENDPOINT}/{repo}/resolve/{revision}/{urllib.parse.quote(path, safe='/')}"
    # 跟随重定向拿最终 CDN 地址；Range 0-0 只取 1 字节。
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Range": "bytes=0-0"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.geturl()
    except urllib.error.HTTPError as e:
        raise DownloadError(f"HuggingFace 解析失败 {e.code}: {url}") from e


def resolve(source: str, meta: dict) -> str:
    if source == "modelscope":
        return resolve_modelscope(meta["repo"], meta["_path"])
    if source == "hf":
        return resolve_hf(meta["repo"], meta["revision"], meta["_path"])
    raise ValueError(source)


def url_factory(sources: list[str], meta: dict):
    errors = []

    def make() -> str:
        for s in sources:
            try:
                return resolve(s, meta)
            except Exception as e:  # noqa: BLE001
                errors.append(f"{s}: {e}")
        raise DownloadError("所有下载源都失败：" + " | ".join(errors))

    return make


def download_single(url: str, dest: Path, expected_size: int, retries: int, timeout: int) -> None:
    part = dest.with_name(dest.name + ".download")
    last = None
    for attempt in range(1, retries + 1):
        try:
            with request(url, timeout=timeout) as r, part.open("wb") as f:
                shutil.copyfileobj(r, f, length=1024 * 1024)
            if part.stat().st_size != expected_size:
                raise DownloadError(f"大小不符：{part.stat().st_size} != {expected_size}")
            os.replace(part, dest)
            return
        except Exception as e:  # noqa: BLE001
            last = e
            part.unlink(missing_ok=True)
            log(f"      重试 {attempt}/{retries}: {e}")
            time.sleep(min(2 * attempt, 10))
    raise DownloadError(f"下载失败：{dest.name}: {last}")


def download_part(url: str, start: int, end: int, part: Path, retries: int, timeout: int) -> None:
    expected = end - start + 1
    if part.is_file() and part.stat().st_size == expected:
        return
    if part.is_file() and part.stat().st_size > expected:
        part.unlink()
    have = part.stat().st_size if part.is_file() else 0
    if have > expected:
        have = 0
        part.unlink(missing_ok=True)

    last = None
    for attempt in range(1, retries + 1):
        req_start = start + have
        try:
            with request(url, headers={"Range": f"bytes={req_start}-{end}"}, timeout=timeout) as r:
                # 有的服务端返回 200 + Content-Range（不是 206），仍然是分段响应。
                if r.status == 200 and not r.headers.get("Content-Range"):
                    raise RangeUnsupported("服务器不支持 Range")
                mode = "ab" if have else "wb"
                with part.open(mode) as f:
                    shutil.copyfileobj(r, f, length=1024 * 1024)
            if part.stat().st_size != expected:
                raise DownloadError(f"分段大小不符：{part.stat().st_size} != {expected}")
            return
        except RangeUnsupported:
            raise
        except Exception as e:  # noqa: BLE001
            last = e
            have = part.stat().st_size if part.is_file() else 0
            log(f"      分段 {start}-{end} 重试 {attempt}/{retries}: {e}")
            time.sleep(min(2 * attempt, 10))
    raise DownloadError(f"分段下载失败 {start}-{end}: {last}")


def download_ranges(make_url, dest: Path, expected_size: int, connections: int,
                    retries: int, timeout: int) -> None:
    n = max(1, min(connections, math.ceil(expected_size / (8 * 1024 * 1024))))
    chunk = math.ceil(expected_size / n)
    parts = []
    for i in range(n):
        start = i * chunk
        end = min(expected_size - 1, start + chunk - 1)
        if start > end:
            continue
        parts.append((start, end, dest.with_name(f"{dest.name}.part{i}")))

    def work(item):
        start, end, part = item
        url = make_url()
        download_part(url, start, end, part, retries, timeout)
        return part

    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=len(parts)) as ex:
            list(ex.map(work, parts))
    except RangeUnsupported:
        for _, _, part in parts:
            part.unlink(missing_ok=True)
        log("      服务器不支持 Range，改为单连接下载")
        download_single(make_url(), dest, expected_size, retries, timeout)
        return

    merged = dest.with_name(dest.name + ".merge")
    with merged.open("wb") as out:
        for _, _, part in parts:
            with part.open("rb") as f:
                shutil.copyfileobj(f, out, length=1024 * 1024)
    if merged.stat().st_size != expected_size:
        merged.unlink(missing_ok=True)
        raise DownloadError(f"合并后大小不符：{merged.stat().st_size} != {expected_size}")
    os.replace(merged, dest)
    for _, _, part in parts:
        part.unlink(missing_ok=True)


def verify_file(path: Path, info: dict, *, warn_text: bool = True) -> bool:
    if not path.is_file():
        log(f"      MISS {path}")
        return False
    actual_size = path.stat().st_size
    if actual_size != info["size"]:
        log(f"      FAIL {path.name}: size {actual_size} != {info['size']}")
        return False
    expected_hash = info.get("sha256")
    if not expected_hash:
        return True
    actual_hash = sha256_file(path)
    if actual_hash == expected_hash:
        return True
    if info.get("binary", True):
        log(f"      FAIL {path.name}: sha256 {actual_hash} != {expected_hash}")
        return False
    if warn_text:
        log(f"      WARN {path.name}: 文本 sha256 不同（可能是换行/序列化差异），大小一致")
    return True


def model_files(meta: dict, dest_root: Path) -> dict[str, Path]:
    return {name: dest_root / meta["dest"] / name for name in meta["files"]}


def already_has_safetensors(meta: dict, dest_root: Path) -> bool:
    conv = meta.get("convert")
    if not conv:
        return False
    p = dest_root / meta["dest"] / conv["to"]
    return p.is_file() and p.stat().st_size > SAFETENSORS_MIN


def download_model(name: str, meta: dict, dest_root: Path, sources: list[str],
                   connections: int, retries: int, timeout: int, force: bool) -> None:
    model_dir = dest_root / meta["dest"]
    model_dir.mkdir(parents=True, exist_ok=True)
    log("")
    log(f"== {name} -> {model_dir}")

    files = meta["files"]
    total = sum(v["size"] for v in files.values())
    log(f"   文件 {len(files)} 个，合计 {human(total)}")

    skip_bin = already_has_safetensors(meta, dest_root) and meta.get("convert", {}).get("from")
    for i, (path, info) in enumerate(files.items(), 1):
        if skip_bin and path == meta["convert"]["from"]:
            log(f"   [{i}/{len(files)}] 跳过 {path}（已有 model.safetensors）")
            continue
        dest = model_dir / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        if not force and dest.is_file() and dest.stat().st_size == info["size"]:
            if verify_file(dest, info):
                log(f"   [{i}/{len(files)}] OK   {path} ({human(info['size'])})")
                continue
        if force and dest.exists():
            dest.unlink()

        meta2 = dict(meta)
        meta2["_path"] = path
        make_url = url_factory(sources, meta2)
        log(f"   [{i}/{len(files)}] GET  {path} ({human(info['size'])})")
        started = time.monotonic()
        if info["size"] >= CHUNK_THRESHOLD:
            download_ranges(make_url, dest, info["size"], connections, retries, timeout)
        else:
            download_single(make_url(), dest, info["size"], retries, timeout)
        if not verify_file(dest, info):
            raise DownloadError(f"校验失败：{dest}")
        cost = max(0.001, time.monotonic() - started)
        log(f"        OK {human(info['size'] / cost)}/s, {cost:.1f}s")


def copy_model(name: str, meta: dict, dest_root: Path, src_root: Path, prune_bin: bool) -> None:
    src_model = src_root / meta["dest"]
    if not src_model.is_dir() and src_root.name == meta["dest"]:
        src_model = src_root
    if not src_model.is_dir():
        raise DownloadError(f"源目录不存在：{src_model}")

    model_dir = dest_root / meta["dest"]
    model_dir.mkdir(parents=True, exist_ok=True)
    log("")
    log(f"== {name} <- {src_model}")

    conv = meta.get("convert")
    src_safetensors = src_model / conv["to"] if conv else None
    has_safetensors = bool(src_safetensors and src_safetensors.is_file())

    for path, info in meta["files"].items():
        if path == (conv or {}).get("from") and has_safetensors:
            log(f"   跳过 {path}（源目录已有 {conv['to']}）")
            continue
        src = src_model / path
        dst = model_dir / path
        if not src.is_file():
            raise DownloadError(f"源目录缺少 {path}: {src}")
        dst.parent.mkdir(parents=True, exist_ok=True)
        if not dst.is_file() or dst.stat().st_size != info["size"]:
            shutil.copy2(src, dst)
        if not verify_file(dst, info):
            raise DownloadError(f"校验失败：{dst}")
        log(f"   OK {path} ({human(info['size'])})")

    if has_safetensors and conv:
        dst = model_dir / conv["to"]
        if not dst.is_file():
            shutil.copy2(src_safetensors, dst)
        log(f"   OK {conv['to']} ({human(dst.stat().st_size)})")


def convert_model(name: str, meta: dict, dest_root: Path, *, no_convert: bool, prune_bin: bool) -> bool:
    conv = meta.get("convert")
    if not conv:
        return True
    model_dir = dest_root / meta["dest"]
    target = model_dir / conv["to"]
    if target.is_file() and target.stat().st_size > SAFETENSORS_MIN:
        log(f"   {name}: 已有 {conv['to']}，跳过转换")
        if prune_bin:
            (model_dir / conv["from"]).unlink(missing_ok=True)
            log(f"   {name}: 已删除 {conv['from']}")
        return True
    src = model_dir / conv["from"]
    if not src.is_file():
        log(f"   {name}: 缺少 {conv['from']}，无法转换")
        return False
    if no_convert:
        log(f"   {name}: --no-convert，跳过转换；TEI 将无法加载该模型")
        return False
    try:
        import torch  # noqa: F401
        import safetensors  # noqa: F401
    except ImportError:
        log("")
        log(f"   {name}: 转换需要 torch + safetensors，请先执行：")
        log("     python3 -m pip install torch safetensors")
        log("   然后重跑本脚本（或手动执行 scripts/convert_to_safetensors.py）。")
        return False
    log(f"   {name}: 转换 {conv['from']} -> {conv['to']} ...")
    subprocess.run(
        [sys.executable, str(ROOT / "scripts" / "convert_to_safetensors.py"), str(model_dir)],
        check=True,
    )
    if prune_bin:
        src.unlink(missing_ok=True)
        log(f"   {name}: 已删除 {conv['from']}")
    return True


def verify_model(name: str, meta: dict, dest_root: Path, *, strict_text: bool = False) -> bool:
    model_dir = dest_root / meta["dest"]
    log("")
    log(f"== 校验 {name} -> {model_dir}")
    ok = True
    conv = meta.get("convert")
    for path, info in meta["files"].items():
        if conv and path == conv.get("from"):
            target = model_dir / conv["to"]
            if target.is_file() and target.stat().st_size > SAFETENSORS_MIN:
                log(f"   OK {conv['to']}（由 {path} 转换）")
                continue
        p = model_dir / path
        if not verify_file(p, info, warn_text=not strict_text):
            ok = False
    if conv:
        target = model_dir / conv["to"]
        if not target.is_file() and not (model_dir / conv["from"]).is_file():
            log(f"   FAIL 既没有 {conv['to']} 也没有 {conv['from']}")
            ok = False
    return ok


def load_manifest() -> dict:
    if not MANIFEST.is_file():
        raise DownloadError(f"找不到 manifest：{MANIFEST}")
    return json.loads(MANIFEST.read_text(encoding="utf-8"))


def main() -> int:
    ap = argparse.ArgumentParser(description="下载/复制 bge embedding 与 rerank 模型权重")
    ap.add_argument("--dest", default=str(DEFAULT_DEST), help="模型根目录（默认 models/）")
    ap.add_argument("--source", choices=["auto", "modelscope", "hf"], default="auto")
    ap.add_argument("--only", choices=["embed", "rerank"], help="只处理一个模型")
    ap.add_argument("--connections", type=int, default=8, help="大文件分段连接数（默认 8）")
    ap.add_argument("--retries", type=int, default=5)
    ap.add_argument("--timeout", type=int, default=60)
    ap.add_argument("--from-dir", help="从本地目录复制（移动硬盘/内网共享），不下载")
    ap.add_argument("--verify-only", action="store_true", help="只校验，不下载/复制")
    ap.add_argument("--strict-text", action="store_true", help="文本文件也严格校验 sha256")
    ap.add_argument("--force", action="store_true", help="强制重新下载")
    ap.add_argument("--prune-bin", action="store_true", help="转换后删除 bge 的 pytorch_model.bin")
    ap.add_argument("--no-convert", action="store_true", help="不自动转换 .bin -> safetensors")
    args = ap.parse_args()

    dest_root = Path(args.dest).expanduser().resolve()
    manifest = load_manifest()
    names = [("embed", "bge-large-zh-v1.5"), ("rerank", "bge-reranker-v2-m3")]
    if args.only:
        names = [x for x in names if x[0] == args.only]
    sources = ["modelscope", "hf"] if args.source == "auto" else [args.source]

    if args.verify_only:
        ok = True
        for _, name in names:
            ok = verify_model(name, manifest["models"][name], dest_root, strict_text=args.strict_text) and ok
        return 0 if ok else 1

    if args.from_dir:
        src_root = Path(args.from_dir).expanduser().resolve()
        for _, name in names:
            copy_model(name, manifest["models"][name], dest_root, src_root, args.prune_bin)
    else:
        log(f"下载源：{', '.join(sources)}；连接数：{args.connections}")
        for _, name in names:
            download_model(
                name, manifest["models"][name], dest_root, sources,
                args.connections, args.retries, args.timeout, args.force,
            )

    ok = True
    for _, name in names:
        meta = manifest["models"][name]
        ok = convert_model(name, meta, dest_root, no_convert=args.no_convert, prune_bin=args.prune_bin) and ok
    for _, name in names:
        ok = verify_model(name, manifest["models"][name], dest_root, strict_text=args.strict_text) and ok

    log("")
    if ok:
        log("完成。TEI 启动：")
        log("  docker compose --profile search up -d embed rerank")
        log("  curl http://localhost:8081/health")
        log("  curl http://localhost:8082/health")
        return 0
    log("存在未完成的文件，请根据上面的提示处理后重跑。")
    return 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except DownloadError as e:
        print(f"ERROR: {e}", file=sys.stderr)
        raise SystemExit(1)
