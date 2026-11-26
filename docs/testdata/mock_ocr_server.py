#!/usr/bin/env python3
"""最小 OCR HTTP 服务，仅用于本地联调/测试。

协议与真实厂商一致：POST multipart/form-data（字段 file），返回 JSON。
按上传文件名里的 page-N 返回不同文本，便于验证"逐页识别 + 页码锚点"。

用法：
    python docs/testdata/mock_ocr_server.py 9099
    # 每页额外耗时 2 秒，用于观察进度条与并发保护
    MOCK_OCR_DELAY=2 python docs/testdata/mock_ocr_server.py 9099

后端配置：
    OCR_ENABLED=true
    OCR_ENDPOINT=http://host.docker.internal:9099/ocr
"""
import json
import os
import re
import sys
import time
from http.server import BaseHTTPRequestHandler, HTTPServer

DELAY = float(os.environ.get("MOCK_OCR_DELAY", "0.3"))


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/health":
            self._json(200, {"ok": True})
        else:
            self._json(404, {"message": "not found"})

    def do_POST(self):
        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length)
        name = "page-1.png"
        m = re.search(rb'filename="([^"]+)"', body)
        if m:
            name = m.group(1).decode("utf-8", "replace")
        page = 1
        pm = re.search(r"page-(\d+)", name)
        if pm:
            page = int(pm.group(1))
        time.sleep(DELAY)
        text = (
            f"第{page}条 本页为第 {page} 页识别结果。\n"
            f"第{page}条之一 资产处置应当进入交易机构公开进行。\n"
        )
        self._json(200, {"text": text, "confidence": 0.93})

    def _json(self, status, payload):
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        sys.stderr.write("[mock-ocr] " + fmt % args + "\n")


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 9099
    print(f"mock OCR listening on 0.0.0.0:{port}, delay={DELAY}s", flush=True)
    HTTPServer(("0.0.0.0", port), Handler).serve_forever()
