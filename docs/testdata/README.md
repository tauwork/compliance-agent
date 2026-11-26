# 测试数据

页面端测试用的样例文件，全部由 `make_testdata.py` 生成（仅标准库，无需装依赖）。

```bash
python docs/testdata/make_testdata.py          # 生成常规样例
python docs/testdata/make_testdata.py --big    # 额外生成 51MB 超限文件（用完删除）
```

| 文件 | 说明 |
|---|---|
| `01-规范文本.md` | 5 条中文条款，命中率 100% |
| `02-GBK编码.txt` | GB18030 编码，验证编码探测 |
| `03-两页文本层.pdf` | 2 页文本层，英文正文（无中文条款号候选） |
| `04-无文本层扫描件.pdf` | 1 页无文本层，验证 OCR / 拒绝 |
| `05-伪装扩展名.pdf` | MZ 文件头 + .pdf 后缀，验证 magic byte 判型 |
| `06-国标格式.docx` | 最小 OOXML，4 段 3 条 |
| `08-扫描照片.png` | 白底 PNG，验证图片摄取 |
| `09-多页扫描件.pdf` | 4 页无文本层，验证进度与页码 |
| `10-两页扫描件.pdf` | 2 页无文本层，验证失败/重试 |
| `11-五页扫描件.pdf` | 5 页无文本层，验证重启续跑 |
| `12-混排扫描件.pdf` | 文/扫/文 三页，验证只 OCR 缺文本页 |
| `13-阿拉伯数字条款.txt` | `第8条` 形式，验证命中率警示 |

## mock OCR 服务

用于没有真实 OCR 服务时联调异步链路，协议与真实服务一致（POST multipart，字段 `file`，返回 JSON）。

```bash
python docs/testdata/mock_ocr_server.py 9099
# 放慢每页耗时，便于观察进度条
MOCK_OCR_DELAY=5 python docs/testdata/mock_ocr_server.py 9099
```

后端需要：

```bash
OCR_ENABLED=true
OCR_ENDPOINT=http://host.docker.internal:9099/ocr
```

注意：mock 服务不识别图片内容，只按文件名 `page-N.png` 返回固定文本，**不能用于验证识别准确率**。
