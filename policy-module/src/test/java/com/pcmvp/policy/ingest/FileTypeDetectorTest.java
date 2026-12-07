package com.pcmvp.policy.ingest;

import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FileTypeDetectorTest {

    private final FileTypeDetector detector = new FileTypeDetector();

    @Test
    void ole2WithWordDocumentIsLegacyDoc() throws Exception {
        assertEquals(FileKind.DOC, detector.detect("材料.doc", ole2With("WordDocument")));
    }

    @Test
    void ole2WithEncryptionInfoIsEncrypted() throws Exception {
        assertEquals(FileKind.ENCRYPTED, detector.detect("加密.docx", ole2With("EncryptionInfo")));
    }

    @Test
    void ole2WithEncryptedPackageIsEncrypted() throws Exception {
        assertEquals(FileKind.ENCRYPTED, detector.detect("加密.docx", ole2With("EncryptedPackage")));
    }

    @Test
    void otherOle2IsRejectedAsLegacyOffice() throws Exception {
        assertEquals(FileKind.LEGACY_DOC, detector.detect("表格.xls", ole2With("Workbook")));
    }

    @Test
    void rtfRenamedToDocIsDetectedByMagic() {
        byte[] rtf = "{\\rtf1\\ansi test}".getBytes(StandardCharsets.US_ASCII);
        assertEquals(FileKind.RTF, detector.detect("伪装.doc", rtf));
    }

    @Test
    void htmlRenamedToDocIsRejected() {
        byte[] html = "<html><body>test</body></html>".getBytes(StandardCharsets.UTF_8);
        assertEquals(FileKind.UNKNOWN, detector.detect("网页.doc", html));
    }

    private byte[] ole2With(String entryName) throws Exception {
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            fs.getRoot().createDocument(entryName, new ByteArrayInputStream(new byte[]{1, 2, 3}));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            fs.writeFilesystem(out);
            return out.toByteArray();
        }
    }
}
