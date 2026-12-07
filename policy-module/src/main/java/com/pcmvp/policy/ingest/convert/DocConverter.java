package com.pcmvp.policy.ingest.convert;

/**
 * 旧版 Word 转换器：把 .doc / .rtf 转成 OOXML 字节。
 * <p>抽象出来的目的：解析器不关心转换是在容器内跑 soffice、还是以后换成独立转换服务。
 */
public interface DocConverter {

    /**
     * @param source       原始文件字节
     * @param originalName 原始文件名，只用于日志，不参与路径拼接
     * @param inputExt     doc 或 rtf
     * @return 转换后的 .docx 字节
     */
    byte[] toDocx(byte[] source, String originalName, String inputExt);
}
