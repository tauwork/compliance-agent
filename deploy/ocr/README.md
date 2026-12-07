# 内网 OCR 服务（RapidOCR / PP-OCR）

政策库扫描件识别的私有化组件。**不依赖任何外部云服务**：模型随镜像内置，容器运行时不联网。

- 引擎：RapidOCR（PP-OCR 检测 + 方向分类 + 识别，ONNXRuntime CPU 推理）
- 接口：`POST /ocr`（multipart 字段 `file`）+ `GET /health`
- 主应用侧：`policy-module` 的 `HttpOcrEngine`，通过 `OCR_ENDPOINT` 调用
- 职责边界：本服务只把「一页图」转成文字；页码合并、进度、重试、人工校对都在主应用

## 快速开始

```bash
# 构建（首次会下载依赖并把模型打进镜像）
docker compose build ocr

# 启动（只起 OCR；主应用随后启动）
docker compose up -d ocr

# 健康检查
curl http://127.0.0.1:8091/health
# {"ok":true,"engine":"rapidocr-ppocr","ready":true}
```

启动整套：

```bash
docker compose up -d --build
```

`docker-compose.yml` 里 `app` 已默认注入：

```
OCR_ENABLED=true
OCR_ENDPOINT=http://ocr:8000/ocr
OCR_ENGINE=rapidocr
OCR_DPI=200
OCR_TIMEOUT_SECONDS=60
OCR_MAX_PAGES=200
OCR_MIN_CONFIDENCE=0.75
```

不需要 OCR 时把 `OCR_ENABLED=false`（或删除 `ocr` 服务），扫描件会明确提示
「暂不支持扫描件与图片（本系统 OCR 未启用）」，不会静默入库半份正文。

## 接口契约

```http
POST /ocr
Content-Type: multipart/form-data

file=@page-1.png
```

```json
{
  "text": "第一行\n第二行",
  "confidence": 0.93,
  "engine": "rapidocr-ppocr",
  "lines": 42,
  "elapsedMs": 860
}
```

- `text`：按阅读顺序、保留换行；空页返回空串
- `confidence`：行置信度按字符数加权平均，`0~1`；无有效文本时为 `null`
- 失败：非 2xx + `{"detail": "..."}`，主应用展示为「OCR 服务返回 xxx」

主应用按页调用，单页 200dpi 渲染。混排 PDF 只对无文本层的页调用本服务。

> 调用方必须用 **HTTP/1.1**。JDK HttpClient 默认会尝试 h2c 升级
> （`Connection: Upgrade`），uvicorn 会回 `Unsupported upgrade request` 并导致
> multipart 解析失败（表现为 422 `Field required: file`）。主应用
> `HttpOcrEngine` 已固定 `HttpClient.Version.HTTP_1_1`。

### 实测（本机 Docker Desktop，4 vCPU）

7 页扫描件（1654×2338，200dpi）：

| 指标 | 结果 |
|---|---|
| 页数 | 7/7 识别成功 |
| 总字符 | 2494 |
| 单页耗时 | 4.3–7.7 秒（首请求多约 3 秒加载模型） |
| 总耗时 | 约 41 秒 |
| 平均置信度 | 0.99（单页 0.976–0.999） |
| 主应用结果 | `ocr_state=done`，`parse_status=needs_review`（条款号命中率 0.40，因原文用「一、」「(一)」编号，需人工校对） |


## 本地验证（任意一页扫描图）

```bash
# PowerShell
curl.exe -F "file=@D:\path\page1.png" http://127.0.0.1:8091/ocr
```

```bash
# 容器内直接跑，不经过网络
docker compose exec ocr python - <<'PY'
from fastapi.testclient import TestClient
from app import app
with open('/tmp/page.png','rb') as f:
    r = TestClient(app).post('/ocr', files={'file': ('p.png', f, 'image/png')})
print(r.status_code, r.json()['text'][:80], r.json()['confidence'])
PY
```

## 配置

| 变量 | 默认 | 说明 |
|---|---|---|
| `OCR_OMP_THREADS` | `4` | 容器内 CPU 推理线程；与 `cpus` 配额一起调 |
| `OCR_MAX_BYTES` | `20971520` | 单页图片上限（20MB） |
| `OCR_MAX_SIDE` | `4000` | 超长边先等比缩小；200dpi A4 约 2339，正常不触发 |
| `OCR_ENGINE_NAME` | `rapidocr-ppocr` | 仅用于回写 `ocr_engine` 与日志 |

主应用侧调参：

| 变量 | 建议 |
|---|---|
| `OCR_DPI` | 默认 `200`；小字/印章多可升 `300`（更慢，收益递减） |
| `OCR_MIN_CONFIDENCE` | 默认 `0.75`；政策金额/期限要求严可提 `0.85` |
| `OCR_MAX_PAGES` | 单份文件 OCR 页数上限，默认 `200`；超限要求拆分 |
| `OCR_TIMEOUT_SECONDS` | 单页超时，默认 `60`；CPU 慢或升到 300dpi 时可加大 |

## 资源与性能

- 模型常驻内存约 `300–600MB`，容器限制 `2g` 足够
- 4 核 CPU：约 `0.3–1s/页`（取决于版面与分辨率）
- 主应用 OCR 线程池为 2 并发（`OcrAsyncConfig`），服务端单进程 + 线程池即可承接
- 单份 200 页约 6–15 分钟，进度通过 `ocr_pages_done` 展示

## 离线 / 内网部署

模型在镜像构建阶段下载并固化在镜像内，运行阶段不需要外网。内网构建机无法联网时：

```bash
# 有网机器
docker save pcm-ocr:local -o pcm-ocr.tar

# 内网机器
docker load -i pcm-ocr.tar
docker compose up -d ocr
```

如需更换引擎（PaddleOCR、商用私有化 OCR、PaddleOCR-VL），**保持上面的 HTTP 契约即可**，
主应用无需改代码；仅把 `OCR_ENDPOINT` 指到新服务。

## 常见问题

**上传后提示「OCR 服务不可达」**
`ocr` 容器没起或应用与它不在同一网络。`docker compose ps` 看健康状态，
应用侧确认 `OCR_ENDPOINT=http://ocr:8000/ocr`（容器内不要写 `127.0.0.1`）。

**识别出空文本**
页面本身空白/几乎无字，或图片分辨率过低。看服务日志里的 `chars=0`；
可提高 `OCR_DPI` 到 300 复测。主应用会把「未识别出文字」标成需人工处理。

**调用方报 422 `Field required: file`**
通常是调用方走了 HTTP/2 cleartext 升级。把客户端钉死 HTTP/1.1；
本项目的 `HttpOcrEngine` 已内置该修复。

**置信度普遍偏低**
扫描质量差（倾斜、噪点、印章遮挡）。先做预处理（去噪/纠偏）或换更高精度模型，
同时把 `OCR_MIN_CONFIDENCE` 适当调高，让结果一律走人工校对。

**重建镜像后模型重新下载**
Docker 构建缓存失效（`requirements.txt` 变更）会重新执行预热层，属预期；
内网请用上面的 `docker save/load` 分发镜像。
