package com.pcmvp.policy.ingest.model;

import java.util.Collections;
import java.util.List;

/** 解析元信息。headerFooter 只留档不进正文：红头文件的密级、版记常写在页眉页脚。 */
public record DocMeta(
        String sourceType,
        String fileHash,
        String encoding,
        Integer pageCount,
        int charCount,
        List<Integer> scannedPages,
        String headerFooter,
        boolean encodingUncertain,
        String note
) {

    public static DocMeta of(String sourceType, String fileHash, String encoding, Integer pageCount,
                             int charCount, List<Integer> scannedPages, String headerFooter,
                             boolean encodingUncertain, String note) {
        return new DocMeta(sourceType, fileHash, encoding, pageCount, charCount,
                scannedPages == null ? Collections.emptyList() : List.copyOf(scannedPages),
                headerFooter == null ? "" : headerFooter, encodingUncertain, note == null ? "" : note);
    }
}
