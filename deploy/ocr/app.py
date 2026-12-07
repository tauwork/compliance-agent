"""内网 OCR 服务：RapidOCR（PP-OCR / ONNXRuntime）+ FastAPI。

契约与 policy-module 的 HttpOcrEngine 对齐：
  POST /ocr  multipart/form-data，字段 file（单页 PNG/JPG）
  200 {"text": "...", "confidence": 0.93}
  GET  /health

只做"把一页图转成文字"，不落盘、不外联、无状态。页码、合并、校对、重试
都由主应用负责（PolicyOcrWorker）。
"""
from __future__ import annotations

import io
import logging
import os
import time
from typing import Any

import numpy as np
from fastapi import FastAPI, File, HTTPException, UploadFile
from PIL import Image, ImageDraw, ImageFont
from rapidocr import RapidOCR
from starlette.concurrency import run_in_threadpool

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("pcm-ocr")

MAX_BYTES = int(os.getenv("OCR_MAX_BYTES", str(20 * 1024 * 1024)))
# 超过长边先等比缩小，避免异常大图把内存/耗时打爆；200dpi A4 约 2339px，正常不触发。
MAX_SIDE = int(os.getenv("OCR_MAX_SIDE", "4000"))
ENGINE_NAME = os.getenv("OCR_ENGINE_NAME", "rapidocr-ppocr")

app = FastAPI(title="pcm-ocr", version="1.0.0")
engine = RapidOCR()


def _as_list(value: Any) -> list:
    if value is None:
        return []
    if isinstance(value, np.ndarray):
        return value.tolist()
    if isinstance(value, (list, tuple)):
        return list(value)
    return [value]


def _extract(out: Any) -> tuple[list[str], list[float | None]]:
    """兼容 RapidOCR 3.x（RapidOCROutput）与 1.x/2.x（(result, elapse)）。"""
    # 3.x: 输出对象带 txts / scores，顺序即阅读顺序（内部已按坐标排序）
    txts = getattr(out, "txts", None)
    if txts is not None:
        scores = getattr(out, "scores", None)
        texts = [str(t) for t in _as_list(txts)]
        raw_scores = _as_list(scores)
        values: list[float | None] = []
        for i in range(len(texts)):
            score = raw_scores[i] if i < len(raw_scores) else None
            values.append(float(score) if score is not None else None)
        return texts, values

    # 1.x/2.x: ([[box, text, score], ...], [elapse...])
    result = out[0] if isinstance(out, tuple) and out and isinstance(out[0], (list, tuple)) else out
    texts, values = [], []
    for item in result or []:
        if not isinstance(item, (list, tuple)) or len(item) < 3:
            continue
        text = item[1]
        score = item[2]
        if text is None:
            continue
        texts.append(str(text))
        try:
            values.append(float(score))
        except (TypeError, ValueError):
            values.append(None)
    return texts, values


def _recognize_array(image: np.ndarray) -> dict:
    begin = time.time()
    out = engine(image)
    texts, scores = _extract(out)

    pairs = [(t, scores[i] if i < len(scores) else None)
             for i, t in enumerate(texts) if t.strip()]
    text = "\n".join(t for t, _ in pairs)
    weighted = [(s, max(1, len(t))) for t, s in pairs if s is not None]
    confidence = None
    if weighted:
        total = sum(w for _, w in weighted)
        confidence = round(sum(s * w for s, w in weighted) / total, 4)

    return {
        "text": text,
        "confidence": confidence,
        "engine": ENGINE_NAME,
        "lines": len(pairs),
        "elapsedMs": int((time.time() - begin) * 1000),
    }


def _decode(data: bytes) -> np.ndarray:
    try:
        with Image.open(io.BytesIO(data)) as img:
            img = img.convert("RGB")
            if max(img.size) > MAX_SIDE:
                scale = MAX_SIDE / max(img.size)
                img = img.resize(
                    (max(1, int(img.width * scale)), max(1, int(img.height * scale))),
                    Image.Resampling.LANCZOS,
                )
            return np.array(img)
    except Exception as e:  # noqa: BLE001 - 统一转成可展示的 400
        raise HTTPException(status_code=400, detail=f"图片无法解码：{e}") from e


@app.get("/health")
def health() -> dict:
    return {"ok": True, "engine": ENGINE_NAME, "ready": engine is not None}


@app.post("/ocr")
async def ocr(file: UploadFile = File(...)) -> dict:
    data = await file.read()
    if not data:
        raise HTTPException(status_code=400, detail="空文件")
    if len(data) > MAX_BYTES:
        raise HTTPException(status_code=413, detail=f"图片超过 {MAX_BYTES // 1024 // 1024}MB 上限")

    image = _decode(data)
    try:
        result = await run_in_threadpool(_recognize_array, image)
    except Exception as e:  # noqa: BLE001 - 让主应用拿到可读原因
        log.exception("ocr failed file=%s", file.filename)
        raise HTTPException(status_code=500, detail=f"OCR 识别失败：{e}") from e

    log.info(
        "ocr page file=%s size=%dx%d chars=%d conf=%s cost=%dms",
        file.filename, image.shape[1], image.shape[0],
        len(result["text"]), result["confidence"], result["elapsedMs"],
    )
    return result


def warmup() -> None:
    """构建期调用：用一张有文字的合成图跑完整链路，确保检测/识别模型都能加载。"""
    img = Image.new("RGB", (480, 96), "white")
    draw = ImageDraw.Draw(img)
    try:
        font = ImageFont.load_default(size=48)
    except TypeError:  # Pillow < 10.1 不支持 size 参数
        font = ImageFont.load_default()
    draw.text((12, 12), "OCR 2026 TEST", fill="black", font=font)
    engine(np.array(img))
    log.info("warmup done engine=%s", ENGINE_NAME)
