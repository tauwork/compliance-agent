#!/usr/bin/env python3
"""生成政策摄取页面端测试数据。只依赖标准库，避免测试环境装包。

用法：python docs/testdata/make_testdata.py
可选：python docs/testdata/make_testdata.py --big   # 额外生成 51MB 超限文件（用完请删）
"""
import os
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))

MD = """# 资产处置管理暂行办法

第一条 为规范资产处置行为，防止国有资产流失，制定本办法。

第二条 资产处置应当坚持公开、公平、公正原则，进入依法设立的交易机构进行。

第三条 单笔账面净值超过 100 万元的资产处置，应当报集团董事会审批。

第四条 资产处置收入应当及时足额上缴，不得坐支、截留或者挪用。

第五条 本办法自发布之日起施行。
"""

GBK_TEXT = """第一条 对外担保应当经董事会审议。
第二条 担保余额不得超过最近一期净资产的百分之五十。
第三条 为关联方提供担保的，关联董事应当回避表决。
"""

ARABIC_TEXT = """第8条 资产处置应当进入交易机构公开进行。
第9条 单笔超过100万元的资产处置应当报批。
第10条 本办法自发布之日起施行。
"""

PDF_PAGES = [
    ["Article 1  This policy governs asset disposal.",
     "Article 2  Disposal shall be conducted publicly."],
    ["Article 3  Any disposal above 1,000,000 CNY needs approval.",
     "Article 4  Proceeds shall be turned over in full."],
]


def pdf_bytes(pages):
    """手写最小 PDF：无需第三方库，文本层可被 PDFBox 抽取。"""
    n = len(pages)
    page_ids = [3 + i for i in range(n)]
    font_id = 3 + n
    content_ids = [font_id + 1 + i for i in range(n)]
    objs = {1: b"<< /Type /Catalog /Pages 2 0 R >>"}
    kids = b" ".join(b"%d 0 R" % pid for pid in page_ids)
    objs[2] = b"<< /Type /Pages /Kids [" + kids + b"] /Count %d >>" % n
    for i, pid in enumerate(page_ids):
        objs[pid] = (b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                     b"/Resources << /Font << /F1 %d 0 R >> >> /Contents %d 0 R >>"
                     % (font_id, content_ids[i]))
    objs[font_id] = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
    for i, cid in enumerate(content_ids):
        ops = [b"BT /F1 14 Tf 72 760 Td 18 TL"]
        for line in pages[i]:
            ops.append(b"(" + line.encode("ascii") + b") Tj T*")
        ops.append(b"ET")
        stream = b"\n".join(ops)
        objs[cid] = b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream"
    out = bytearray(b"%PDF-1.4\n")
    offsets = {}
    for oid in sorted(objs):
        offsets[oid] = len(out)
        out += b"%d 0 obj\n" % oid + objs[oid] + b"\nendobj\n"
    xref = len(out)
    maxid = max(objs)
    out += b"xref\n0 %d\n" % (maxid + 1) + b"0000000000 65535 f \n"
    for oid in range(1, maxid + 1):
        out += b"%010d 00000 n \n" % offsets[oid]
    out += (b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n"
            % (maxid + 1, xref))
    return bytes(out)


def write(name, data):
    path = os.path.join(HERE, name)
    mode = "wb" if isinstance(data, bytes) else "w"
    kwargs = {} if isinstance(data, bytes) else {"encoding": "utf-8", "newline": "\n"}
    with open(path, mode, **kwargs) as f:
        f.write(data)
    print("written", name, os.path.getsize(path), "bytes")


def make_docx(name):
    """最小 OOXML：Word 能打开，POI 能读段落。"""
    paragraphs = [
        "资产租赁管理办法",
        "第一条 对外出租资产应当履行内部决策程序。",
        "第二条 租赁期限超过五年的，应当公开招租。",
        "第三条 租金不得低于评估价。",
    ]
    body = "".join(
        "<w:p><w:r><w:t>%s</w:t></w:r></w:p>" % p for p in paragraphs
    )
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        "<w:body>%s<w:sectPr/></w:body></w:document>" % body
    )
    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        "</Types>"
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>'
        "</Relationships>"
    )
    path = os.path.join(HERE, name)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", content_types)
        z.writestr("_rels/.rels", rels)
        z.writestr("word/document.xml", document)
    print("written", name, os.path.getsize(path), "bytes")


def make_png(name, width=600, height=800):
    """白底 PNG：用于走 OCR 链路的图片上传用例（识别内容由 mock 服务决定）。"""
    import struct
    import zlib

    raw = b"".join(b"\x00" + b"\xff\xff\xff" * width for _ in range(height))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b""))
    write(name, data)


def main():
    write("01-规范文本.md", MD)
    with open(os.path.join(HERE, "02-GBK编码.txt"), "wb") as f:
        f.write(GBK_TEXT.encode("gb18030"))
    print("written 02-GBK编码.txt")
    write("03-两页文本层.pdf", pdf_bytes(PDF_PAGES))
    write("04-无文本层扫描件.pdf", pdf_bytes([[]]))
    write("09-多页扫描件.pdf", pdf_bytes([[], [], [], []]))
    write("10-两页扫描件.pdf", pdf_bytes([[], []]))
    write("11-五页扫描件.pdf", pdf_bytes([[], [], [], [], []]))
    write("12-混排扫描件.pdf", pdf_bytes([["Article 1  Text layer page."], [], ["Article 3  Text layer page."]]))
    write("05-伪装扩展名.pdf", b"MZ\x90\x00\x03\x00\x00\x00this is not a pdf")
    make_docx("06-国标格式.docx")
    make_png("08-扫描照片.png")
    write("13-阿拉伯数字条款.txt", ARABIC_TEXT)
    if "--big" in sys.argv:
        path = os.path.join(HERE, "07-超限51MB.txt")
        with open(path, "wb") as f:
            f.write(b"a" * (51 * 1024 * 1024))
        print("written 07-超限51MB.txt", os.path.getsize(path))


if __name__ == "__main__":
    main()
