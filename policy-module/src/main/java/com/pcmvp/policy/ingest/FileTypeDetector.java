package com.pcmvp.policy.ingest;

import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.util.Locale;

/**
 * 依据文件头判型。扩展名可以随便改，magic byte 不行：
 * 一个改了后缀的 exe/zip 不该走到解析器里，也不该被存成 .pdf。
 */
@Component
public class FileTypeDetector {

    private static final byte[] PDF = {'%', 'P', 'D', 'F'};
    private static final byte[] ZIP = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] ZIP_EMPTY = {0x50, 0x4B, 0x05, 0x06};
    private static final byte[] OLE2 = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0};
    /** RTF 文件头：{\rtf1 ... */
    private static final byte[] RTF = {'{', '\\', 'r', 't', 'f'};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] GIF = {'G', 'I', 'F', '8'};
    private static final byte[] BMP = {'B', 'M'};
    private static final byte[] TIFF_LE = {'I', 'I', 0x2A, 0x00};
    private static final byte[] TIFF_BE = {'M', 'M', 0x00, 0x2A};

    public FileKind detect(String filename, byte[] bytes) {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (bytes == null || bytes.length == 0) {
            return FileKind.UNKNOWN;
        }
        if (startsWith(bytes, PDF)) {
            return FileKind.PDF;
        }
        if (startsWith(bytes, ZIP) || startsWith(bytes, ZIP_EMPTY)) {
            // 只有 OOXML 的 docx 才是我们认的压缩包；其余 zip 一律拒绝，避免解压炸弹与误判
            return name.endsWith(".docx") ? FileKind.DOCX : FileKind.UNKNOWN;
        }
        if (startsWith(bytes, RTF)) {
            return FileKind.RTF;
        }
        if (startsWith(bytes, OLE2)) {
            return detectOle2(bytes);
        }
        if (startsWith(bytes, PNG) || startsWith(bytes, JPEG) || startsWith(bytes, GIF)
                || startsWith(bytes, BMP) || startsWith(bytes, TIFF_LE) || startsWith(bytes, TIFF_BE)
                || isWebp(bytes)) {
            return FileKind.IMAGE;
        }
        if (name.endsWith(".pdf") || name.endsWith(".docx") || name.endsWith(".doc")) {
            // 扩展名声称是文档，内容却不是对应容器：直接判未知，别让解析器去啃
            return FileKind.UNKNOWN;
        }
        if (hasNulByte(bytes)) {
            return FileKind.UNKNOWN;
        }
        if (name.endsWith(".md") || name.endsWith(".markdown")) {
            return FileKind.MD;
        }
        return FileKind.TXT;
    }

    /**
     * OLE2 只是一个容器：Word 97-2003、加密 OOXML、xls/ppt 都长这样。
     * 必须看内部流名才能分流，否则加密 docx 会被当成老式 .doc 去解析。
     */
    private FileKind detectOle2(byte[] bytes) {
        try (POIFSFileSystem poifs = new POIFSFileSystem(new ByteArrayInputStream(bytes))) {
            var root = poifs.getRoot();
            if (root.hasEntryCaseInsensitive("EncryptionInfo")
                    || root.hasEntryCaseInsensitive("EncryptedPackage")) {
                return FileKind.ENCRYPTED;
            }
            if (root.hasEntryCaseInsensitive("WordDocument")) {
                return FileKind.DOC;
            }
        } catch (Exception e) {
            // 损坏的 OLE2 不在这里抛：交给上层按不支持格式提示，避免 500
        }
        return FileKind.LEGACY_DOC;
    }

    private boolean isWebp(byte[] b) {
        return b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
    }

    private boolean hasNulByte(byte[] bytes) {
        int limit = Math.min(bytes.length, 8192);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
