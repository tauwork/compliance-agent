# 内网 OCR 服务：RapidOCR（PP-OCR ONNXRuntime）+ FastAPI。
# 与主应用解耦：应用只通过 HTTP 契约调用，换引擎不用改 Java 代码。
FROM python:3.11-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1 \
    OMP_NUM_THREADS=4

WORKDIR /app

# opencv-python-headless 不需要 libGL；只补 onnxruntime 依赖的 OpenMP 运行库
RUN apt-get update \
    && apt-get install -y --no-install-recommends libgomp1 \
    && rm -rf /var/lib/apt/lists/*

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app.py .

# 构建期预热：把 PP-OCR 的检测/识别模型下载进镜像，运行时可完全断网。
# 失败则构建失败，避免运行到第一页才发现模型缺失。
RUN python -c "import app; app.warmup()"

EXPOSE 8000

CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8000"]
