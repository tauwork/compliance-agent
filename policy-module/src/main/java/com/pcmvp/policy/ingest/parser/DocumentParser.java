package com.pcmvp.policy.ingest.parser;

import com.pcmvp.policy.ingest.FileKind;
import com.pcmvp.policy.ingest.model.DocumentParseException;
import com.pcmvp.policy.ingest.model.ParsedDocument;

/**
 * 文档解析器。实现按 {@link FileKind} 路由；paste 不走这里。
 * <p>parserVersion 参与去重键（file_hash + parser_version）：解析逻辑升级后，
 * 同一份文件可以重解析，而不会被旧结果挡住。
 */
public interface DocumentParser {

    String parserVersion();

    boolean supports(FileKind kind);

    String sourceType(FileKind kind);

    ParsedDocument parse(byte[] bytes, String filename, String fileHash) throws DocumentParseException;
}
