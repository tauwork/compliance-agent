#!/usr/bin/env python
"""
把 HuggingFace 的 pytorch_model.bin 转成 TEI 需要的 model.safetensors。

用法（在装有 torch + safetensors 的环境）：
  python scripts/convert_to_safetensors.py models/bge-large-zh-v1.5

TEI 只加载 safetensors；BAAI/bge-large-zh-v1.5 官方仓库当前只有 pytorch_model.bin，
所以离线部署前需要这一步。其他已经有 model.safetensors 的模型不需要执行。
"""
import argparse
import os
import sys

import torch
from safetensors.torch import save_file


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("model_dir", help="包含 pytorch_model.bin 的模型目录")
    parser.add_argument("--bin", default="pytorch_model.bin")
    parser.add_argument("--out", default="model.safetensors")
    args = parser.parse_args()

    src = os.path.join(args.model_dir, args.bin)
    dst = os.path.join(args.model_dir, args.out)
    if not os.path.isfile(src):
        print(f"not found: {src}", file=sys.stderr)
        return 2
    if os.path.exists(dst) and os.path.getsize(dst) > 0:
        print(f"already exists: {dst}")
        return 0

    print(f"loading {src} ...")
    try:
        state = torch.load(src, map_location="cpu", weights_only=True)
    except TypeError:
        state = torch.load(src, map_location="cpu")

    # 去掉 DataParallel 前缀并确保连续
    clean = {}
    for k, v in state.items():
        if k.startswith("module."):
            k = k[len("module."):]
        clean[k] = v.contiguous()

    print(f"writing {dst} ({len(clean)} tensors) ...")
    save_file(clean, dst, metadata={"format": "pt"})
    print("done")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
