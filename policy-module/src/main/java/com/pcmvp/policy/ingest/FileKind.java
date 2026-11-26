package com.pcmvp.policy.ingest;

/** 输入类型。判型以文件头（magic byte）为准，扩展名只作辅助。 */
public enum FileKind {

    TXT("txt"),
    MD("md"),
    DOCX("docx"),
    PDF("pdf"),
    /** 图片：没有文本层，一律走 OCR 异步队列 */
    IMAGE(null),
    /** 老式二进制 .doc / 加密 docx（OLE2 复合文档） */
    LEGACY_DOC(null),
    UNKNOWN(null);

    private final String ext;

    FileKind(String ext) {
        this.ext = ext;
    }

    /** 落盘扩展名，只来自枚举，不来自用户输入，天然规避路径穿越 */
    public String ext() {
        return ext;
    }
}
