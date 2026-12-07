package com.pcmvp.policy.ingest;

/** 输入类型。判型以文件头（magic byte）为准，扩展名只作辅助。 */
public enum FileKind {

    TXT("txt"),
    MD("md"),
    DOCX("docx"),
    /** 老式 Word 97-2003 二进制 .doc：容器内 LibreOffice 转 docx 后解析 */
    DOC("doc"),
    /** RTF：常被 WPS/网页导出成 .doc 后缀，同样交给 LibreOffice 转换 */
    RTF("rtf"),
    PDF("pdf"),
    /** 图片：没有文本层，一律走 OCR 异步队列 */
    IMAGE(null),
    /** 其他 OLE2 复合文档（.xls/.ppt 等），当前不支持 */
    LEGACY_DOC(null),
    /** 加密的 OOXML / .doc（OLE2 内有 EncryptionInfo/EncryptedPackage） */
    ENCRYPTED(null),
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
